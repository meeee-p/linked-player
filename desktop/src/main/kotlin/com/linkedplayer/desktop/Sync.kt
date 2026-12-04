package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.shared.SyncData
import com.linkedplayer.shared.SyncEnvelope
import com.linkedplayer.shared.SyncGroup
import com.linkedplayer.shared.SyncHistory
import com.linkedplayer.shared.SyncHistoryEntry
import com.linkedplayer.shared.SyncJson
import com.linkedplayer.shared.SyncMerge
import com.linkedplayer.shared.SyncPlay
import com.linkedplayer.shared.SyncPlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Keeps favorites, playlists, links, plays and History the same as on the phones, through the
 * server: the same document and merge (shared Kotlin, :core) as Android's ServerSync and the
 * iPhone's SyncEngine. One hidden playlist whose description is "IPS1:" + base64(raw DEFLATE(JSON)),
 * merged three ways against the state after the last sync, so each device's own changes win.
 * Songs are named by server ids; a PC song uses its server copy's id (or stays on this PC only).
 */
object Sync {
    private const val PREFIX = "IPS1:"
    private var pending: Job? = null

    var syncing by mutableStateOf(false)
        private set
    var lastSynced by mutableStateOf(Prefs.long("syncLast", 0L))
        private set
    var lastError by mutableStateOf(Prefs.string("syncError"))
        private set
    var enabled by mutableStateOf(Prefs.bool("syncEnabled", true))
        private set

    fun changeEnabled(on: Boolean) { enabled = on; Prefs.set("syncEnabled", on); if (on) appScope.launch { sync() } }

    private val deviceId: String by lazy { Prefs.string("syncDevice") ?: UUID.randomUUID().toString().also { Prefs.set("syncDevice", it) } }

    /** Forgets the last sync (another server or user, or disconnecting). */
    fun reset() {
        Files.file("sync_base.json").delete()
        Prefs.remove("syncLast"); Prefs.remove("syncError")
        lastSynced = 0; lastError = null
    }

    private var pendingAt = 0L

    /**
     * Syncs a while after a change, so several quick edits go in one sync: half a minute for
     * library changes, 15 minutes when only plays and History changed (a sync after every song
     * used the connection the music needs). A sync already due sooner is kept.
     */
    fun syncSoon(afterMs: Long = 30_000) {
        val due = System.currentTimeMillis() + afterMs
        if (pending?.isActive == true && pendingAt <= due) return
        pending?.cancel()
        pendingAt = due
        pending = appScope.launch { delay(afterMs); sync() }
    }

    suspend fun sync() {
        val c = App.server ?: return
        if (!enabled || syncing || !App.libraryReady) return
        syncing = true
        App.syncStatusChanged()
        val t0 = System.currentTimeMillis()
        try {
            val before = App.state
            val mine = toSync(before)
            val base = readBase(c)
            var merged: SyncData? = null
            for (attempt in 0 until 3) {
                val remote = Subsonic.readSyncData(c)
                val remoteEnv = remote?.let { decode(it.second) } ?: SyncEnvelope()
                // Songs the server now knows by a new id are found again by their file path.
                val current = App.serverSongs.mapNotNull { s -> s.serverPath?.let { s.id to it } }.toMap()
                val merged0 = SyncMerge.mergeKeepingPaths(base, mine, remoteEnv.data, current)
                // Restoring from sync history: that day's playlist or favorites go into this sync.
                val result = pendingRestore?.invoke(merged0) ?: merged0
                if (remote != null && result == remoteEnv.data) { merged = result; break }
                val text = encode(SyncEnvelope(1, remoteEnv.rev + 1, deviceId, result))
                val id = Subsonic.writeSyncData(c, remote?.first, text)
                val check = Subsonic.readSyncData(c)
                if (check?.first == id && check.second == text) { merged = result; break }
                val other = check?.let { runCatching { decode(it.second) }.getOrNull() }
                if (other == null || other.writer == deviceId) throw ServerError("Your server didn't keep the sync data whole, so nothing was changed.")
                // Another device wrote at the same moment: merge again with theirs.
            }
            val result = merged ?: throw ServerError("Another device kept syncing at the same time. Try again in a moment.")
            writeBase(result, c)
            if (pendingRestore != null) { pendingRestore = null; DebugLog.info("sync", "Restored from sync history") }
            runCatching { saveDailyCopy(c, result) }.onFailure { DebugLog.warn("sync", "Couldn't save today's sync history copy", it) }
            if (copyToNavidrome) runCatching { copyToServer(c, result) }.onFailure { DebugLog.warn("sync", "Couldn't copy favorites and playlists to Navidrome", it) }
            // Changed here while syncing? Leave it; the next sync brings both together.
            if (App.state == before) App.replaceFromSync(fromSync(result, before)) else syncSoon()
            lastSynced = System.currentTimeMillis(); Prefs.set("syncLast", lastSynced)
            lastError = null; Prefs.remove("syncError")
            DebugLog.info("sync", "Synced with the server in ${System.currentTimeMillis() - t0} ms")
        } catch (e: Exception) {
            lastError = e.message ?: "Sync failed."; Prefs.set("syncError", lastError)
            DebugLog.warn("sync", lastError ?: "Sync failed", e)
        } finally {
            syncing = false
            App.syncStatusChanged()
        }
    }

    // ---------------- Sync history (a copy each day, a week kept; SyncHistory in :core) ----------------

    /** Applied to the merged data in the next sync (set by [restore]). */
    private var pendingRestore: ((SyncData) -> SyncData)? = null

    // ---------------- Copy to Navidrome: favorites as stars, playlists as real playlists ----------------

    var copyToNavidrome by mutableStateOf(Prefs.bool("copyToNavidrome", false))
        private set

    fun changeCopyToNavidrome(on: Boolean) {
        copyToNavidrome = on; Prefs.set("copyToNavidrome", on)
        Files.load(CopyState.serializer(), "navidrome_copy.json")?.let { Files.save(it.copy(hash = ""), CopyState.serializer(), "navidrome_copy.json") }
        if (on) appScope.launch { sync() }
    }

    /** What this PC last copied (per server and user), so it only unstars its own stars. */
    @kotlinx.serialization.Serializable
    data class CopyState(val owner: String = "", val hash: String = "", val songs: Set<String> = emptySet(), val albums: Set<String> = emptySet(), val written: Map<String, String> = emptyMap())

    private suspend fun copyToServer(c: ServerConfig, data: SyncData) {
        val M = com.linkedplayer.shared.NavidromeMirror
        val owner = c.url + "|" + c.user
        val state = Files.load(CopyState.serializer(), "navidrome_copy.json")?.takeIf { it.owner == owner } ?: CopyState(owner)
        val hash = M.dataHash(data)
        if (state.hash == hash) return
        val t0 = System.currentTimeMillis()
        val (starred, starredAlbums) = Subsonic.starred(c)
        val plan = M.plan(data, starred, starredAlbums, state.songs, state.albums, Subsonic.ownPlaylists(c), state.written)
        if (plan.star.isNotEmpty() || plan.starAlbums.isNotEmpty()) Subsonic.setStars(c, plan.star, plan.starAlbums, true)
        if (plan.unstar.isNotEmpty() || plan.unstarAlbums.isNotEmpty()) Subsonic.setStars(c, plan.unstar, plan.unstarAlbums, false)
        val written = state.written.toMutableMap()
        for (w in plan.writes) { Subsonic.writeCopiedPlaylist(c, w); written[w.appId] = M.songsHash(w.songs) }
        for ((id, name) in plan.renames) Subsonic.renamePlaylist(c, id, name)
        for (id in plan.deletes) runCatching { Subsonic.deletePlaylist(c, id) }
        val ids = data.playlists.map { it.id }.toSet()
        Files.save(CopyState(owner, hash, data.favorites.toSet(), data.favoriteAlbums.toSet(), written.filterKeys { it in ids }), CopyState.serializer(), "navidrome_copy.json")
        if (!plan.isEmpty) DebugLog.info("sync", "Copied to Navidrome in ${System.currentTimeMillis() - t0} ms: " +
            "${plan.star.size + plan.starAlbums.size} starred, ${plan.unstar.size + plan.unstarAlbums.size} unstarred, " +
            "${plan.writes.size} playlists written, ${plan.deletes.size} removed")
    }

    private suspend fun saveDailyCopy(c: ServerConfig, data: SyncData) {
        val day = java.time.LocalDate.now().toString()
        val key = "syncHistoryDay|" + c.url + "|" + c.user
        if (Prefs.string(key) == day) return
        val existing = Subsonic.playlistsNamed(c, SyncHistory.PREFIX)
        val name = SyncHistory.nameFor(day)
        if (name !in existing) {
            Subsonic.writePlaylistComment(c, null, name, encode(SyncEnvelope(1, 0, deviceId, data)))
            DebugLog.info("sync", "Saved today's copy of the sync data (sync history)")
        }
        for (id in SyncHistory.outdated(existing + (name to ""))) if (id.isNotEmpty()) runCatching { Subsonic.deletePlaylist(c, id) }
        Prefs.set(key, day)
    }

    /** The days in the sync history, newest first (playlist id, "yyyy-MM-dd"). */
    suspend fun historyDays(): List<Pair<String, String>> {
        val c = App.server ?: return emptyList()
        return SyncHistory.days(Subsonic.playlistsNamed(c, SyncHistory.PREFIX))
    }

    suspend fun historyDay(playlistId: String): SyncData {
        val c = App.server ?: throw ServerError("Not connected.")
        return decode(Subsonic.playlistComment(c, playlistId)).data
    }

    /** The sync data as of this PC's last sync, to compare a day with. */
    suspend fun lastSyncedData(): SyncData = App.server?.let { readBase(it) } ?: SyncData()

    /** Puts a playlist (or, with null, the favorite songs) from [then] back, in a sync now. */
    fun restore(then: SyncData, playlistId: String?) {
        pendingRestore = { now -> if (playlistId == null) SyncHistory.restoreFavorites(now, then) else SyncHistory.restorePlaylist(now, then, playlistId) }
        appScope.launch { sync() }
    }

    // ---------------- This PC's data ↔ the shared document ----------------

    private fun key(id: String): String? = if (id.startsWith("file:")) App.serverCopyOfLocal[id] else id
    private fun keys(ids: List<String>): List<String> = ids.mapNotNull(::key).distinct()

    private fun syncGroups(groups: List<LinkGroup>): List<SyncGroup> = groups.mapNotNull { g ->
        val ks = g.songIds.mapNotNull(::key)
        if (ks.size != g.songIds.size) null else SyncGroup(g.id, ks, g.color) // a song not on the server: this PC only
    }

    /** An album's server id: for a PC album, the server album of one of its songs' copies. */
    private fun albumKey(albumId: String): String? {
        if (!albumId.startsWith("file-album:")) return albumId
        val album = App.albumsById[albumId] ?: return null
        return album.songs.firstNotNullOfOrNull { App.serverSong(it)?.albumId }
    }

    private fun albumId(key: String): String {
        if (App.albumsById[key] != null) return key
        val song = App.serverSongs.firstOrNull { it.albumId == key } ?: return key
        return App.localCopyOfServer[song.id]?.let { App.songsById[it]?.albumId } ?: key
    }

    fun toSync(s: LibraryState) = SyncData(
        favorites = keys(s.favorites),
        favoriteAlbums = s.favoriteAlbums.mapNotNull(::albumKey).sorted(),
        favoriteArtists = s.favoriteArtists.sorted(),
        groups = SyncMerge.oneGroupPerSong(syncGroups(s.groups)),
        playlists = s.playlists.map { p ->
            SyncPlaylist(p.id, p.name, p.description, p.favorite, keys(p.songIds), SyncMerge.oneGroupPerSong(syncGroups(p.groups)), p.art)
        },
        plays = s.plays.mapNotNull { p -> key(p.song)?.let { SyncPlay(it, p.start, p.length) } },
        history = s.history.filter { it.at > s.historyClearedAt }.mapNotNull { h -> key(h.song)?.let { SyncHistoryEntry(it, h.at) } },
        historyClearedAt = s.historyClearedAt,
    )

    fun fromSync(d: SyncData, before: LibraryState): LibraryState {
        fun ids(keys: List<String>) = keys.map(App::canonical).distinct()
        /** Puts this PC's unsynced songs back where they were. */
        fun withUnsynced(synced: List<String>, local: List<String>): List<String> {
            val out = synced.toMutableList()
            local.forEachIndexed { i, id -> if (key(id) == null && id !in out) out.add(minOf(i, out.size), id) }
            return out
        }
        fun groups(synced: List<SyncGroup>, local: List<LinkGroup>): List<LinkGroup> {
            val keptLocal = local.filter { g -> g.songIds.any { key(it) == null } }
            val taken = keptLocal.flatMap { it.songIds }.toSet()
            return keptLocal + synced.map { g -> LinkGroup(g.id, ids(g.songs).filter { it !in taken }, g.color) }.filter { it.songIds.size >= 2 }
        }
        val old = before.playlists.associateBy { it.id }
        return LibraryState(
            favorites = withUnsynced(ids(d.favorites), before.favorites),
            favoriteAlbums = d.favoriteAlbums.map(::albumId).toSet() + before.favoriteAlbums.filter { albumKey(it) == null },
            favoriteArtists = d.favoriteArtists.toSet(),
            groups = groups(d.groups, before.groups),
            playlists = d.playlists.map { sp ->
                val o = old[sp.id]
                Playlist(sp.id, sp.name, sp.summary, sp.favorite, withUnsynced(ids(sp.songs), o?.songIds ?: emptyList()), groups(sp.groups, o?.groups ?: emptyList()), sp.art)
            },
            plays = (d.plays.map { PlayRecord(App.canonical(it.song), it.start, it.length) } + before.plays.filter { key(it.song) == null }).sortedBy { it.start },
            history = (d.history.map { HistoryEntry(App.canonical(it.song), it.at) } + before.history.filter { key(it.song) == null && it.at > d.historyClearedAt }).sortedBy { it.at },
            historyClearedAt = d.historyClearedAt,
        )
    }

    // ---------------- The document ----------------

    /** [prefix] + base64(raw DEFLATE([text])), as the other apps write it. */
    fun pack(prefix: String, text: String): String {
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        d.setInput(text.toByteArray(Charsets.UTF_8)); d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return prefix + Base64.getEncoder().encodeToString(out.toByteArray())
    }

    fun unpack(prefix: String, text: String): String? = runCatching {
        if (!text.startsWith(prefix)) return null
        val inf = Inflater(true)
        inf.setInput(Base64.getDecoder().decode(text.removePrefix(prefix).trim()))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inf.end()
        out.toString(Charsets.UTF_8)
    }.getOrNull()

    private fun encode(env: SyncEnvelope) = pack(PREFIX, SyncJson.encode(env))

    private fun decode(text: String): SyncEnvelope {
        if (text.isBlank()) return SyncEnvelope()
        if (!text.startsWith(PREFIX)) throw ServerError("The sync data on the server is from a newer version of the app. Update the app.")
        val json = unpack(PREFIX, text) ?: throw ServerError("The sync data on the server couldn't be read.")
        return SyncJson.decode(json)
    }

    // ---------------- The state after the last sync, per server and user ----------------

    private fun owner(c: ServerConfig) = c.url + "|" + c.user

    private suspend fun readBase(c: ServerConfig): SyncData = withContext(Dispatchers.IO) {
        if (Prefs.string("syncBaseOwner") != owner(c)) SyncData()
        else runCatching { SyncJson.decodeData(Files.file("sync_base.json").readText()) }.getOrDefault(SyncData())
    }

    private suspend fun writeBase(d: SyncData, c: ServerConfig) = withContext(Dispatchers.IO) {
        runCatching { Files.file("sync_base.json").writeText(SyncJson.encodeData(d)) }
        Prefs.set("syncBaseOwner", owner(c))
    }
}
