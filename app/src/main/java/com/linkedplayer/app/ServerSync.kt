package com.linkedplayer.app

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.shared.SyncData
import com.linkedplayer.shared.SyncEnvelope
import com.linkedplayer.shared.SyncGroup
import com.linkedplayer.shared.SyncHistoryEntry
import com.linkedplayer.shared.SyncJson
import com.linkedplayer.shared.SyncMerge
import com.linkedplayer.shared.SyncNames
import com.linkedplayer.shared.SyncPlay
import com.linkedplayer.shared.SyncPlaylist
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Keeps favorites, playlists, links, play counts and History the same on every device (this phone
 * and the iPhone app) through the music server.
 *
 * Subsonic has nowhere to keep links, playlist images or a play log, so everything lives in one
 * document: the description of a hidden playlist on the server ([RemoteLibrary.SYNC_PLAYLIST]),
 * compressed. A sync reads it, merges it with this phone's library ([SyncMerge], in :shared, the
 * same code the iPhone uses), writes the result back if it changed, and applies it here.
 *
 * Songs are named by their server ids ([SyncIds]), so the same song matches on every device even
 * when this phone plays its own copy. Songs that have no server copy simply stay out of sync.
 *
 * Syncs run while the app is open: when it starts, about half a minute after a change, and when it
 * goes to the background. Plays made while the app is closed go across the next time it's open.
 */
object ServerSync {
    /** Shown in the Server tab. Main thread only. */
    var syncing by mutableStateOf(false)
        private set
    var lastSynced by mutableStateOf(0L)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    private const val PREFIX = "IPS1:" // raw DEFLATE + base64 (Apple's Compression framework reads the same)
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "server-sync") }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("sync", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled", true)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("enabled", on).apply()

    fun load(context: Context) {
        lastSynced = prefs(context).getLong("lastSynced", 0L)
        lastError = prefs(context).getString("lastError", null)
    }

    /** A random id for this install, so a device can tell its own writes from another's. */
    private fun deviceId(context: Context): String {
        val p = prefs(context)
        return p.getString("device", null) ?: UUID.randomUUID().toString().also { p.edit().putString("device", it).apply() }
    }

    /** Forgets the last sync (a different server or user, or disconnecting). */
    fun reset(context: Context) {
        prefs(context).edit().remove("lastSynced").remove("lastError").apply()
        baseFile(context).delete()
        pendingRestore = null
        SyncIds.forgetPhoneKeys(context) // another server has its own names for the songs
        main.post { lastSynced = 0L; lastError = null }
    }

    /** What the app has right now, captured on the main thread. */
    class Local(
        val ids: SyncIds,
        val history: List<PlayHistory.Entry>,
        val historyClearedAt: Long,
    )

    /** What a sync brought in, for the screens to pick up. */
    class Applied(val libraryChanged: Boolean, val history: List<PlayHistory.Entry>?, val historyClearedAt: Long, val newPlays: Int)

    /**
     * Runs a sync in the background. [show] is called on the main thread in the same step that puts
     * the result into the library, so no change made on a screen can fall in between: the screens
     * save whole lists from their own copy, which would write over what the sync just brought in.
     * It isn't called when nothing was put in.
     */
    fun sync(context: Context, local: Local, show: (Applied) -> Unit) {
        val app = context.applicationContext
        if (RemoteLibrary.config(app) == null || !enabled(app)) return
        main.post { syncing = true }
        worker.execute {
            val t0 = System.currentTimeMillis()
            val result = runCatching { runSync(app, local, show) }
            val error = result.exceptionOrNull()?.let { it.message ?: "Couldn't sync with the server." }
            if (error != null) com.linkedplayer.shared.DebugLog.warn("sync", error, result.exceptionOrNull())
            else com.linkedplayer.shared.DebugLog.info("sync", "Synced with the server in ${System.currentTimeMillis() - t0} ms")
            val now = System.currentTimeMillis()
            prefs(app).edit().apply {
                if (error == null) putLong("lastSynced", now).remove("lastError") else putString("lastError", error)
            }.apply()
            main.post {
                syncing = false
                if (error == null) { lastSynced = now; lastError = null } else lastError = error
            }
        }
    }

    private fun runSync(app: Context, local: Local, show: (Applied) -> Unit) {
        val restore = pendingRestore
        pendingRestore = null
        try {
            runSync(app, local, show, restore)
        } catch (e: Exception) {
            if (pendingRestore == null) pendingRestore = restore // for the next sync
            throw e
        }
    }

    private fun runSync(app: Context, local: Local, show: (Applied) -> Unit, restore: ((SyncData) -> SyncData)?) {
        val ids = local.ids
        val server = serverKey(app)
        // Disconnected, or connected to another server, while this was running: nothing of it belongs there.
        fun checkServer() { if (serverKey(app) != server) throw IOException("The server was changed during the sync.") }
        val before = LibraryData.get(app)
        val mine = snapshot(app, before, ids, local)
        val base = readBase(app)
        var merged: SyncData? = null
        for (attempt in 1..3) {
            val remote = RemoteLibrary.readSyncData(app)
            val remoteEnv = remote?.second?.let(::decode) ?: SyncEnvelope()
            val current = RemoteLibrary.currentPaths(app)
            val moved = com.linkedplayer.shared.PathMatch.renames(base.paths + remoteEnv.data.paths + mine.paths, current)
            if (moved.isNotEmpty()) com.linkedplayer.shared.DebugLog.info("sync", "${moved.size} songs have new server ids; found again by their file path")
            val merged0 = SyncMerge.mergeKeepingPaths(base, mine, remoteEnv.data, current)
            // Restoring from sync history: that day's playlist or favorites go into this sync.
            val result = restore?.invoke(merged0) ?: merged0
            if (remote != null && result == remoteEnv.data) {
                merged = result
                break
            }
            checkServer()
            val text = encode(SyncEnvelope(rev = remoteEnv.rev + 1, writer = deviceId(app), data = result))
            val id = RemoteLibrary.writeSyncData(app, remote?.first, text)
            val check = RemoteLibrary.readSyncData(app)?.takeIf { it.first == id }?.second
            if (check == text) {
                merged = result
                break
            }
            // Someone else wrote at the same moment (try again with theirs), or the server cut ours short.
            val other = check?.let { runCatching { decode(it) }.getOrNull() }
            if (other == null || other.writer == deviceId(app)) {
                throw IOException("Your server didn't keep the sync data whole, so nothing was changed.")
            }
        }
        val result = merged ?: throw IOException("Another device kept syncing at the same time. Try again in a moment.")
        checkServer()
        writeBase(app, SyncMerge.baseUntilApplied(base, mine, result))
        if (restore != null) com.linkedplayer.shared.DebugLog.info("sync", "Restored from sync history")
        runCatching { saveDailyCopy(app, result) }.onFailure { com.linkedplayer.shared.DebugLog.warn("sync", "Couldn't save today's sync history copy", it) }
        if (copyToNavidrome(app)) runCatching { copyToServer(app, result) }.onFailure { com.linkedplayer.shared.DebugLog.warn("sync", "Couldn't copy favorites and playlists to Navidrome", it) }
        checkServer()
        // "Last synced" only once the library has it (see baseUntilApplied).
        if (apply(app, before, mine, result, ids, local, show)) writeBase(app, result)
        else com.linkedplayer.shared.DebugLog.info("sync", "The library changed during the sync; the next one brings both together")
    }

    // ---- Copy to Navidrome: favorites as stars, playlists as real playlists (NavidromeMirror in :core) ----

    fun copyToNavidrome(context: Context): Boolean = prefs(context).getBoolean("copyToNavidrome", false)

    fun setCopyToNavidrome(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("copyToNavidrome", on).remove("copyHash|" + serverKey(context)).apply()
    }

    /** After a sync: brings Navidrome's stars and copied playlists in line with [data], if anything changed. */
    private fun copyToServer(app: Context, data: SyncData) {
        val M = com.linkedplayer.shared.NavidromeMirror
        val key = serverKey(app)
        val p = prefs(app)
        val hash = M.dataHash(data)
        if (p.getString("copyHash|$key", null) == hash) return
        val t0 = System.currentTimeMillis()
        val (starred, starredAlbums) = RemoteLibrary.starred(app)
        val lastSongs = p.getStringSet("copySongs|$key", emptySet()).orEmpty()
        val lastAlbums = p.getStringSet("copyAlbums|$key", emptySet()).orEmpty()
        val written = JSONObject(p.getString("copyWritten|$key", null) ?: "{}").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.toMutableMap()
        val plan = M.plan(data, starred, starredAlbums, lastSongs, lastAlbums, RemoteLibrary.ownPlaylists(app), written)
        if (plan.star.isNotEmpty() || plan.starAlbums.isNotEmpty()) RemoteLibrary.setStars(app, plan.star, plan.starAlbums, true)
        if (plan.unstar.isNotEmpty() || plan.unstarAlbums.isNotEmpty()) RemoteLibrary.setStars(app, plan.unstar, plan.unstarAlbums, false)
        for (w in plan.writes) { RemoteLibrary.writeCopiedPlaylist(app, w); written[w.appId] = M.songsHash(w.songs) }
        for ((id, name) in plan.renames) RemoteLibrary.renamePlaylist(app, id, name)
        for (id in plan.deletes) runCatching { RemoteLibrary.deletePlaylist(app, id) }
        val ids = data.playlists.map { it.id }.toSet()
        p.edit()
            .putString("copyHash|$key", hash)
            .putStringSet("copySongs|$key", data.favorites.toSet())
            .putStringSet("copyAlbums|$key", data.favoriteAlbums.toSet())
            .putString("copyWritten|$key", JSONObject(written.filterKeys { it in ids }).toString())
            .apply()
        if (!plan.isEmpty) com.linkedplayer.shared.DebugLog.info("sync",
            "Copied to Navidrome in ${System.currentTimeMillis() - t0} ms: ${plan.star.size + plan.starAlbums.size} starred, " +
                "${plan.unstar.size + plan.unstarAlbums.size} unstarred, ${plan.writes.size} playlists written, ${plan.deletes.size} removed")
    }

    // ---- Sync history (a copy each day on the server, a week kept; see SyncHistory in :core) ----

    /** Applied to the merged data in the next sync (set by [restore]). */
    @Volatile private var pendingRestore: ((SyncData) -> SyncData)? = null

    private fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** The first sync of the day (on any device) saves a copy of the sync data and drops the oldest. */
    private fun saveDailyCopy(app: Context, data: SyncData) {
        val day = today()
        val key = "historyDay|" + serverKey(app)
        if (prefs(app).getString(key, null) == day) return
        val existing = RemoteLibrary.playlistsNamed(app, com.linkedplayer.shared.SyncHistory.PREFIX)
        val name = com.linkedplayer.shared.SyncHistory.nameFor(day)
        if (name !in existing) {
            RemoteLibrary.writePlaylistComment(app, null, name, encode(SyncEnvelope(rev = 0, writer = deviceId(app), data = data)))
            com.linkedplayer.shared.DebugLog.info("sync", "Saved today's copy of the sync data (sync history)")
        }
        for (id in com.linkedplayer.shared.SyncHistory.outdated(existing + (name to ""))) {
            if (id.isNotEmpty()) runCatching { RemoteLibrary.deletePlaylist(app, id) }
        }
        prefs(app).edit().putString(key, day).apply()
    }

    /** The days in the sync history, newest first (playlist id, "yyyy-MM-dd"). Blocks. */
    fun historyDays(context: Context): List<Pair<String, String>> =
        com.linkedplayer.shared.SyncHistory.days(RemoteLibrary.playlistsNamed(context.applicationContext, com.linkedplayer.shared.SyncHistory.PREFIX))

    /** One day's sync data. Blocks. */
    fun historyDay(context: Context, playlistId: String): SyncData =
        decode(RemoteLibrary.playlistComment(context.applicationContext, playlistId)).data

    /** The sync data as of this phone's last sync, to compare a day with. */
    fun lastSynced(context: Context): SyncData = readBase(context.applicationContext)

    /** Puts a playlist (or, with null, the favorite songs) from [then] back in the next sync. */
    fun restore(then: SyncData, playlistId: String?) {
        pendingRestore = { now ->
            if (playlistId == null) com.linkedplayer.shared.SyncHistory.restoreFavorites(now, then)
            else com.linkedplayer.shared.SyncHistory.restorePlaylist(now, then, playlistId)
        }
    }

    // ---- This phone's library as sync data, and back ----

    private fun snapshot(app: Context, c: LibraryContents, ids: SyncIds, local: Local): SyncData {
        fun keys(list: List<Long>) = list.mapNotNull(ids::songKey).distinct()
        fun groupsOf(groups: List<LinkGroup>): List<SyncGroup> {
            val onlyHere = SyncNames.groupsOnlyHere(groups.map { it.songIds }, ids::songKey)
            return groups.filterIndexed { i, _ -> i !in onlyHere }.map { g -> SyncGroup(g.id, g.songIds.mapNotNull(ids::songKey), g.color, g.name) }
        }
        return SyncData(
            favorites = keys(c.favorites),
            favoriteAlbums = c.favoriteAlbums.mapNotNull(ids::albumKey).distinct().sorted(),
            favoriteArtists = c.favoriteArtists.sorted(),
            groups = SyncMerge.oneGroupPerSong(groupsOf(c.groups)),
            playlists = c.playlists.map { p ->
                SyncPlaylist(p.id, p.name, p.description, p.favorite, keys(p.songIds), SyncMerge.oneGroupPerSong(groupsOf(p.groups)), SyncArt.forSync(app, p))
            },
            plays = PlayLog.read(app).mapNotNull { e -> ids.songKey(e.songId)?.let { SyncPlay(it, e.startedSec, e.durationSec) } }
                .distinctBy { it.song to it.start }.sortedBy { it.start },
            history = local.history.mapNotNull { e -> ids.songKey(e.songId)?.let { SyncHistoryEntry(it, e.at) } }
                .filter { it.at > local.historyClearedAt }.takeLast(SyncData.HISTORY_MAX),
            historyClearedAt = local.historyClearedAt,
            removed = HandRemovals.forSync(app, c.favorites, c.playlists.associate { it.id to it.songIds }, ids::songKey),
        )
    }

    /**
     * Puts [result] into this phone's library, keeping anything that can't be synced (songs not on
     * the server). False when the library changed since the sync started: then it's left alone.
     */
    private fun apply(
        app: Context, before: LibraryContents, mine: SyncData, result: SyncData, ids: SyncIds, local: Local, show: (Applied) -> Unit,
    ): Boolean {
        fun songIds(keys: List<String>, localList: List<Long>) =
            SyncNames.songsHere(keys, localList.filter(ids::isHere), ids::songKey, ids::phoneCopy, ids::songId)
        /** [synced] with this phone's unsynced songs put back where they were. */
        fun withUnsynced(synced: List<Long>, localList: List<Long>): List<Long> {
            val out = synced.toMutableList()
            localList.forEachIndexed { i, id -> if (ids.songKey(id) == null && id !in out) out.add(minOf(i, out.size), id) }
            return out
        }
        fun groupsFrom(synced: List<SyncGroup>, localGroups: List<LinkGroup>): List<LinkGroup> {
            val onlyHere = SyncNames.groupsOnlyHere(localGroups.map { it.songIds }, ids::songKey)
            val kept = localGroups.filterIndexed { i, _ -> i in onlyHere }
            val taken = kept.flatMap { it.songIds }.toSet()
            val others = localGroups.flatMap { it.songIds }.filterNot { it in taken }
            val fromServer = synced.map { LinkGroup(it.id, songIds(it.songs, others), it.color, it.name) }
                .map { g -> g.copy(songIds = g.songIds.filterNot { it in taken }) }.filter { it.songIds.size >= 2 }
            // A second group of the same songs goes last, so the next sync sends the same one of the two.
            val (unsynced, doubles) = kept.partition { g -> g.songIds.any { ids.songKey(it) == null } }
            return unsynced + fromServer + doubles
        }

        val byId = before.playlists.associateBy { it.id }
        val minePlaylists = mine.playlists.associateBy { it.id }
        val playlists = result.playlists.map { sp ->
            val old = byId[sp.id]
            var artVersion = old?.artVersion ?: 0L
            if (sp.art != minePlaylists[sp.id]?.art) artVersion = SyncArt.applyFromSync(app, sp.id, sp.art)
            Playlist(
                sp.id, sp.name, old?.songIds.orEmpty().let { withUnsynced(songIds(sp.songs, it), it) }, groupsFrom(sp.groups, old?.groups.orEmpty()),
                sp.summary, sp.favorite, artVersion,
            )
        }
        val albums = SyncNames.songsHere(
            result.favoriteAlbums, before.favoriteAlbums.filter(ids::hasAlbum), ids::albumKey, ids::phoneAlbum, ids::albumId,
        ).toSet() + before.favoriteAlbums.filter { ids.albumKey(it) == null }
        val after = LibraryContents(
            favorites = withUnsynced(songIds(result.favorites, before.favorites), before.favorites),
            favoriteAlbums = albums,
            favoriteArtists = result.favoriteArtists.toSet(),
            groups = groupsFrom(result.groups, before.groups),
            playlists = playlists,
        )
        // Changed on this phone while syncing? Leave it; the next sync (soon) brings both together.
        if (LibraryData.get(app) != before) return false

        // Plays and History: under the name the song was played by here.
        val played = HashMap<String, Long>()
        for (e in local.history) if (e.songId > 0 && ids.isHere(e.songId)) ids.songKey(e.songId)?.let { played.putIfAbsent(it, e.songId) }
        fun one(name: String): Long = ids.phoneCopy(name) ?: played[name] ?: ids.songId(name)

        // Plays from the other devices: counts, Recently Played and Listening Stats.
        val minePlays = mine.plays.map { it.song to it.start }.toHashSet()
        val newPlays = result.plays.filter { (it.song to it.start) !in minePlays }
            .map { PlayLog.Entry(one(it.song), it.start, it.length) }
        if (newPlays.isNotEmpty()) PlayStats.addSyncedPlays(app, newPlays)

        val history = if (result.history != mine.history || result.historyClearedAt != mine.historyClearedAt) {
            val unsyncedHistory = local.history.filter { ids.songKey(it.songId) == null && it.at > result.historyClearedAt }
            (result.history.map { PlayHistory.Entry(one(it.song), it.at) } + unsyncedHistory).sortedBy { it.at }
        } else null
        // The library and the screens' copy of it change together, on the main thread.
        val swap = FutureTask {
            LibraryData.replaceIfUnchanged(app, before, after)?.also {
                show(Applied(after != before, history, result.historyClearedAt, newPlays.size))
            }
        }
        main.post(swap)
        val saved = swap.get() ?: return false
        saved.get() // on disk before the sync counts as done
        return true
    }

    // ---- The document on the server ----

    fun encode(env: SyncEnvelope): String = pack(PREFIX, SyncJson.encode(env))

    /** [prefix] + base64(raw DEFLATE([text])): small enough for a playlist description. */
    fun pack(prefix: String, text: String): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(raw)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return prefix + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun decode(text: String): SyncEnvelope {
        if (text.isBlank()) return SyncEnvelope()
        if (!text.startsWith(PREFIX)) throw IOException("The sync data on the server is from a newer version of the app. Update the app.")
        return SyncJson.decode(unpack(PREFIX, text))
    }

    /** The text [pack] packed. */
    fun unpack(prefix: String, text: String): String {
        val bytes = Base64.decode(text.removePrefix(prefix), Base64.NO_WRAP)
        val inflater = Inflater(true)
        inflater.setInput(bytes)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inflater.end()
        return out.toString("UTF-8")
    }

    // ---- The last synced state ("base"), per server and user ----

    private fun baseFile(context: Context) = File(context.filesDir, "sync_base.json")

    private fun serverKey(context: Context) = RemoteLibrary.config(context)?.let { it.baseUrl + "|" + it.user } ?: ""

    private fun readBase(context: Context): SyncData {
        val f = baseFile(context)
        if (!f.exists() || prefs(context).getString("baseServer", null) != serverKey(context)) return SyncData()
        return runCatching { SyncJson.decodeData(f.readText()) }.getOrDefault(SyncData())
    }

    private fun writeBase(context: Context, data: SyncData) {
        val f = baseFile(context)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(SyncJson.encodeData(data))
        tmp.renameTo(f)
        prefs(context).edit().putString("baseServer", serverKey(context)).apply()
    }
}

/**
 * Song and album names that are the same on every device: the server's ids. Built on the main
 * thread from the library as loaded; phone songs use their server copy's id ([Dedup.serverCopyOf]).
 */
class SyncIds(private val context: Context, songs: List<Song>, albums: List<Album>) {
    private val songKeys = HashMap<Long, String>()
    private val songByKey = HashMap<String, Long>()
    private val albumKeys = HashMap<Long, String>()
    private val albumByKey = HashMap<String, Long>()

    private val inLibrary = HashSet<Long>()
    private val albumsHere = HashSet<Long>()

    /** Every name asked for so far (an album's id with an "a" in front). */
    private val asked = HashMap<String, String?>()

    init {
        for (s in songs) {
            inLibrary.add(s.id)
            val key = serverKey(s.id) ?: continue
            songKeys[s.id] = key
            songByKey.putIfAbsent(key, s.id)
        }
        for (a in albums) {
            albumsHere.add(a.id)
            val key = a.songs.firstNotNullOfOrNull { s -> serverTrack(s.id)?.albumServerId?.takeIf { it.isNotBlank() } } ?: continue
            albumKeys[a.id] = key
            albumByKey.putIfAbsent(key, a.id)
        }
        rememberPhoneKeys(context, songKeys, albumKeys)
    }

    fun isHere(id: Long): Boolean = id in inLibrary
    fun hasAlbum(id: Long): Boolean = id in albumsHere

    private fun serverTrack(id: Long): RemoteTrack? {
        val serverId = if (RemoteLibrary.isRemote(id)) id else Dedup.serverCopyOf(id) ?: return null
        return RemoteLibrary.track(context, serverId)
    }

    // A server song the server now lists under a new id still has its old one here, so server
    // sync can find it again by its path (instead of treating it as a phone-only song).
    private fun serverKey(id: Long): String? = serverTrack(id)?.serverId ?: RemoteLibrary.serverIdEverSeen(context, id)

    /**
     * The server's id for a song here, or null if it isn't on the server. A phone song whose server
     * copy isn't known right now (storage permission taken away, an SD card out, "Hide copies" off)
     * keeps the server id it last had: otherwise the next sync would read it as taken out of every
     * playlist and pass that on to the other devices.
     */
    fun songKey(id: Long): String? = once("$id") { songKeys[id] ?: serverKey(id) ?: phoneKeys(context)["$id"] }

    /**
     * One answer for the whole sync. A song can get its server copy while a sync runs (the server's
     * song list comes in): a song that wasn't sent as "only on this phone" would then look like one
     * that another device took out, and leave its playlist.
     */
    private fun once(name: String, find: () -> String?): String? {
        if (name !in asked) asked[name] = find()
        return asked[name]
    }

    companion object {
        private var known: HashMap<String, String>? = null
        private fun file(context: Context) = File(context.filesDir, "sync_phone_keys.txt")

        /**
         * Every phone song's and phone album's server id seen so far (`filesDir/sync_phone_keys.txt`,
         * "id<TAB>key" lines, an album's id with an "a" in front).
         */
        @Synchronized
        fun phoneKeys(context: Context): HashMap<String, String> = known ?: HashMap<String, String>().also { map ->
            runCatching {
                file(context).takeIf { it.exists() }?.forEachLine { line ->
                    val tab = line.indexOf('\t')
                    if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            }
            known = map
        }

        @Synchronized
        fun forgetPhoneKeys(context: Context) {
            known = HashMap()
            file(context).delete()
        }

        @Synchronized
        private fun rememberPhoneKeys(context: Context, songs: Map<Long, String>, albums: Map<Long, String>) {
            val map = phoneKeys(context)
            var changed = false
            fun remember(id: String, key: String) { if (map[id] != key) { map[id] = key; changed = true } }
            for ((id, key) in songs) if (id > 0) remember("$id", key)
            for ((id, key) in albums) if (id > 0) remember("a$id", key)
            if (!changed) return
            runCatching {
                val f = file(context)
                val tmp = File(f.path + ".tmp")
                tmp.writeText(map.entries.joinToString("\n") { "${it.key}\t${it.value}" })
                tmp.renameTo(f)
            }
        }
    }

    /** The song here for a server id: the one in the library (a phone copy wins), else the server song's id. */
    fun songId(key: String): Long = songByKey[key] ?: Dedup.canonical(RemoteLibrary.songIdFor(key))

    /** This phone's own copy of a server song, or null. */
    fun phoneCopy(key: String): Long? = songId(key).takeIf { it > 0 && songByKey[key] == it }

    fun albumKey(id: Long): String? = once("a$id") { albumKeys[id] ?: phoneKeys(context)["a$id"] }

    /** The phone album a server album is shown as, or null. */
    fun phoneAlbum(key: String): Long? = albumByKey[key]?.takeIf { it > 0 }

    fun albumId(key: String): Long = albumByKey[key] ?: RemoteLibrary.albumIdFor(key)
}

/**
 * Playlist images in the sync data: a smaller copy (600 px JPEG, base64) so the document stays
 * small. The copy made for a given image version is kept, so the same image gives the same text
 * on every sync (and isn't re-encoded each time).
 */
object SyncArt {
    private fun dir(context: Context) = File(context.filesDir, "sync-art")
    private fun cached(context: Context, id: String, version: Long) = File(dir(context), "$id-$version.txt")

    fun forSync(context: Context, p: Playlist): String? {
        if (p.artVersion == 0L) return null
        val file = PlaylistArt.file(context, p.id)
        if (!file.exists()) return null
        val cache = cached(context, p.id, p.artVersion)
        if (cache.exists()) return cache.readText()
        val bytes = prepareArt(file.readBytes(), maxSide = 600)?.jpeg ?: return null
        val text = Base64.encodeToString(bytes, Base64.NO_WRAP)
        dir(context).mkdirs()
        dir(context).listFiles()?.filter { it.name.startsWith(p.id + "-") }?.forEach { it.delete() }
        cache.writeText(text)
        return text
    }

    /** Saves an image that came from another device. Returns the playlist's new image version (0 = none). */
    fun applyFromSync(context: Context, id: String, art: String?): Long {
        dir(context).listFiles()?.filter { it.name.startsWith("$id-") }?.forEach { it.delete() }
        if (art == null) {
            PlaylistArt.delete(context, id)
            return 0L
        }
        val bytes = runCatching { Base64.decode(art, Base64.NO_WRAP) }.getOrNull()
        if (bytes == null || BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) return 0L
        if (!PlaylistArt.save(context, id, bytes)) return 0L
        val version = System.currentTimeMillis()
        dir(context).mkdirs()
        cached(context, id, version).writeText(art)
        return version
    }
}
