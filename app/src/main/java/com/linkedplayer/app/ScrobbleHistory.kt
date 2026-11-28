package com.linkedplayer.app

import android.content.Context
import java.io.File
import com.linkedplayer.shared.HistoryItem
import com.linkedplayer.shared.HistoryShare

/**
 * Your whole Last.fm listening history, kept on the phone so Listening Stats can combine it with
 * the plays counted in this app (on any device, through server sync).
 *
 * Stored in `filesDir/lastfm_scrobbles.tsv`, oldest first, one scrobble a line:
 * time (epoch seconds) TAB artist TAB title TAB album. The first import reads everything
 * (200 scrobbles a request); later ones only ask for what's newer.
 */
object ScrobbleHistory {
    data class Scrobble(val time: Long, val artist: String, val title: String, val album: String)

    private fun file(context: Context) = File(context.filesDir, "lastfm_scrobbles.tsv")
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("lastfm_history", Context.MODE_PRIVATE)

    fun lastImport(context: Context): Long = prefs(context).getLong("lastImport", 0L)
    fun count(context: Context): Int = prefs(context).getInt("count", 0)

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    fun read(context: Context): List<Scrobble> = runCatching {
        // Names repeat a lot in a long history: keep one copy of each string.
        val names = HashMap<String, String>()
        fun one(x: String) = names.getOrPut(x) { x }
        val out = ArrayList<Scrobble>(maxOf(16, count(context)))
        file(context).bufferedReader().useLines { lines ->
            for (line in lines) {
                val p = line.split('\t')
                if (p.size < 3) continue
                val time = p[0].toLongOrNull() ?: continue
                out += Scrobble(time, one(p[1]), one(p[2]), one(p.getOrElse(3) { "" }))
            }
        }
        out
    }.getOrDefault(emptyList())

    /**
     * Brings in scrobbles newer than the last import (all of them the first time). Blocks; reports
     * (page, pages) to [progress]. Returns how many new scrobbles arrived.
     */
    fun update(context: Context, client: LastFm, progress: (Int, Int) -> Unit): Int {
        val user = client.username ?: throw LastFmException(9, "Not signed in to Last.fm")
        val p = prefs(context)
        if (p.getString("user", null) != user) {
            // Another account: start over.
            file(context).delete()
            p.edit().clear().putString("user", user).apply()
        }
        val newest = p.getLong("newest", 0L)
        val fresh = client.scrobblesSince(if (newest > 0) newest + 1 else 0L, progress)
            .filter { it.time > newest }
            .distinctBy { it.time }
            .sortedBy { it.time }
        if (fresh.isNotEmpty()) {
            java.io.FileWriter(file(context), true).buffered().use { w ->
                for (it in fresh) w.write("${it.time}\t${clean(it.artist)}\t${clean(it.title)}\t${clean(it.album)}\n")
            }
        }
        p.edit()
            .putLong("newest", maxOf(newest, fresh.lastOrNull()?.time ?: 0L))
            .putInt("count", p.getInt("count", 0) + fresh.size)
            .putLong("lastImport", System.currentTimeMillis())
            .apply()
        return fresh.size
    }
    // ---- Shared through the server (HistoryShare, in :core), so it's imported from Last.fm once ----

    private const val PACK = "IPH1:"

    /**
     * Takes the history from the server, when another device already imported it and this phone
     * has none. Blocks. Returns how many scrobbles arrived (0 if the server has none for [user]).
     */
    fun fetchFromServer(context: Context, user: String, progress: (Int, Int) -> Unit): Int {
        if (RemoteLibrary.config(context) == null || count(context) > 0) return 0
        val parts = RemoteLibrary.playlistsNamed(context, HistoryShare.PREFIX)
            .mapNotNull { (name, id) -> HistoryShare.partOf(name)?.let { it to id } }
            .sortedBy { it.first }
        if (parts.isEmpty()) return 0
        var items = emptyList<HistoryItem>()
        parts.forEachIndexed { i, (_, id) ->
            progress(i, parts.size)
            val text = RemoteLibrary.playlistComment(context, id)
            if (!text.startsWith(PACK)) return@forEachIndexed
            val part = HistoryShare.decode(ServerSync.unpack(PACK, text))
            if (part.user.equals(user, ignoreCase = true)) items = HistoryShare.merge(items, part.items)
        }
        if (items.isEmpty()) return 0
        java.io.FileWriter(file(context), false).buffered().use { w ->
            for (it in items) w.write("${it.time}\t${clean(it.artist)}\t${clean(it.title)}\t${clean(it.album)}\n")
        }
        prefs(context).edit()
            .putString("user", user)
            .putLong("newest", items.last().time)
            .putInt("count", items.size)
            .putString("shared", HistoryShare.parts(user, items).joinToString(",") { "${it.part}:${it.items.size}" })
            .apply()
        return items.size
    }

    /**
     * Puts the history on the server for the other devices: only the parts this phone has more of
     * than it last put there (normally just the newest). Blocks.
     */
    fun shareToServer(context: Context, user: String) {
        if (RemoteLibrary.config(context) == null) return
        val p = prefs(context)
        val shared = p.getString("shared", "")!!.split(',').mapNotNull { e ->
            val kv = e.split(':'); if (kv.size == 2) kv[0].toIntOrNull()?.let { it to (kv[1].toIntOrNull() ?: 0) } else null
        }.toMap().toMutableMap()
        val items = read(context).map { HistoryItem(it.time, it.artist, it.title, it.album) }
        val parts = HistoryShare.parts(user, items)
        if (parts.none { (shared[it.part] ?: 0) < it.items.size }) return
        val existing = RemoteLibrary.playlistsNamed(context, HistoryShare.PREFIX)
        for (part in parts) {
            if ((shared[part.part] ?: 0) >= part.items.size) continue
            val name = HistoryShare.nameFor(part.part)
            RemoteLibrary.writePlaylistComment(context, existing[name], name, ServerSync.pack(PACK, HistoryShare.encode(part)))
            shared[part.part] = part.items.size
            p.edit().putString("shared", shared.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()
        }
    }
}


/**
 * Listening Stats over everything: Last.fm scrobbles from any app, joined with the plays counted
 * in Linked Player. A scrobble came from Linked Player when one of its plays started at the
 * same moment (the app scrobbles with the play's start time); plays that were never scrobbled
 * (Last.fm off, or not signed in) are added from the play log. Pure.
 *
 * Built for long histories (hundreds of thousands of scrobbles): names are normalized once each
 * (cached), [join] runs once in the background, and [compute] counts a period in a single pass.
 */
object CombinedStats {
    /** One play. [songId] is the library song, when there is one; the keys are normalized names. */
    class Play(
        val time: Long, val artist: String, val title: String, val album: String, val songId: Long?, val fromApp: Boolean,
        val artistKey: String, val songKey: String, val albumKey: String,
        /** Length in seconds when known (a library song), else 0. */
        val length: Long = 0,
    )

    data class Entry(val name: String, val detail: String, val plays: Int, val appPlays: Int, val songId: Long?)

    class Result(
        val plays: Int,
        val appPlays: Int,
        val artistCount: Int,
        val topSongs: List<Entry>,
        val topArtists: List<Entry>,
        val topAlbums: List<Entry>,
        /** Newest first. */
        val recent: List<Play>,
    )

    /** How far apart (seconds) a scrobble and an app play may start and still be the same play. */
    private const val SAME_PLAY_SEC = 5

    /**
     * Joins [scrobbles] with the app's [appPlays] (song id → library song through [song]);
     * [find] matches a scrobble's artist and title to a library song. Sorted by time.
     */
    fun join(
        scrobbles: List<ScrobbleHistory.Scrobble>,
        appPlays: List<PlayLog.Entry>,
        song: (Long) -> Song?,
        find: (String, String) -> Song?,
    ): List<Play> {
        val keys = HashMap<String, String>()
        fun key(s: String) = keys.getOrPut(s) { Dedup.matchKey(s) }
        val found = HashMap<String, Song>()
        val missing = HashSet<String>()
        fun findSong(artist: String, title: String): Song? {
            val k = artist + "\u0000" + title
            found[k]?.let { return it }
            if (k in missing) return null
            val s = find(artist, title)
            if (s == null) missing += k else found[k] = s
            return s
        }

        val sortedApp = appPlays.sortedBy { it.startedSec }
        val starts = LongArray(sortedApp.size) { sortedApp[it].startedSec }
        val used = BooleanArray(starts.size)
        fun claim(t: Long): Boolean {
            var i = java.util.Arrays.binarySearch(starts, t - SAME_PLAY_SEC).let { if (it < 0) -it - 1 else it }
            // binarySearch may land on any of several equal starts: step back to the first.
            while (i > 0 && starts[i - 1] >= t - SAME_PLAY_SEC) i--
            while (i < starts.size && starts[i] <= t + SAME_PLAY_SEC) {
                if (!used[i]) { used[i] = true; return true }
                i++
            }
            return false
        }
        fun play(time: Long, artist: String, title: String, album: String, songId: Long?, fromApp: Boolean, length: Long): Play {
            val a = key(artist)
            return Play(time, artist, title, album, songId, fromApp, a, a + "|" + key(title), if (album.isBlank()) "" else a + "|" + key(album), length)
        }

        val out = ArrayList<Play>(scrobbles.size + appPlays.size)
        for (s in scrobbles) {
            val song = findSong(s.artist, s.title)
            out += play(s.time, s.artist, s.title, s.album, song?.id, claim(s.time), (song?.durationMs ?: 0L) / 1000)
        }
        // App plays that never reached Last.fm.
        for ((i, e) in sortedApp.withIndex()) {
            if (used[i]) continue
            val s = song(e.songId) ?: continue
            out += play(e.startedSec, s.artist, s.title, s.album, s.id, true, if (e.durationSec > 0) e.durationSec else s.durationMs / 1000)
        }
        out.sortBy { it.time }
        return out
    }

    private class Count(val first: Play) {
        var plays = 0
        var app = 0
        var songId: Long? = null
        fun add(p: Play) {
            plays++
            if (p.fromApp) app++
            if (songId == null) songId = p.songId
        }
    }

    /** Stats for the plays at or after [fromSec]. [all] must be sorted by time (as [join] returns it). One pass. */
    fun compute(all: List<Play>, fromSec: Long, limit: Int = 10, recentCount: Int = 50): Result {
        // First play in the period (binary search: the list is sorted by time).
        var lo = 0
        var hi = all.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (all[mid].time < fromSec) lo = mid + 1 else hi = mid
        }
        val songs = HashMap<String, Count>()
        val artists = HashMap<String, Count>()
        val albums = HashMap<String, Count>()
        var app = 0
        for (i in lo until all.size) {
            val p = all[i]
            if (p.fromApp) app++
            songs.getOrPut(p.songKey) { Count(p) }.add(p)
            artists.getOrPut(p.artistKey) { Count(p) }.add(p)
            if (p.albumKey.isNotEmpty()) albums.getOrPut(p.albumKey) { Count(p) }.add(p)
        }
        fun top(counts: Map<String, Count>, name: (Play) -> String, detail: (Play) -> String): List<Entry> =
            counts.values.sortedByDescending { it.plays }.take(limit)
                .map { Entry(name(it.first), detail(it.first), it.plays, it.app, it.songId) }
        val period = all.size - lo
        return Result(
            plays = period,
            appPlays = app,
            artistCount = artists.size,
            topSongs = top(songs, { it.title }, { it.artist }),
            topArtists = top(artists, { it.artist }, { "" }),
            topAlbums = top(albums, { it.album }, { it.artist }),
            recent = (all.size - 1 downTo maxOf(lo, all.size - recentCount)).map { all[it] },
        )
    }
}
