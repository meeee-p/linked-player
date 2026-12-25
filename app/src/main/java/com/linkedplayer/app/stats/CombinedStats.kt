package com.linkedplayer.app.stats

import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Song
import com.linkedplayer.shared.StatsPlay
import java.util.Arrays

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
    // One play is a [StatsPlay] (shared with the other apps; its songId is the library song id as text).

    data class Entry(val name: String, val detail: String, val plays: Int, val appPlays: Int, val songId: Long?)

    class Result(
        val plays: Int,
        val appPlays: Int,
        val artistCount: Int,
        val topSongs: List<Entry>,
        val topArtists: List<Entry>,
        val topAlbums: List<Entry>,
        /** Newest first. */
        val recent: List<StatsPlay>,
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
    ): List<StatsPlay> {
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
            var i = Arrays.binarySearch(starts, t - SAME_PLAY_SEC).let { if (it < 0) -it - 1 else it }
            // binarySearch may land on any of several equal starts: step back to the first.
            while (i > 0 && starts[i - 1] >= t - SAME_PLAY_SEC) i--
            while (i < starts.size && starts[i] <= t + SAME_PLAY_SEC) {
                if (!used[i]) { used[i] = true; return true }
                i++
            }
            return false
        }
        fun play(time: Long, artist: String, title: String, album: String, songId: Long?, fromApp: Boolean, length: Long): StatsPlay {
            val a = key(artist)
            return StatsPlay(time, artist, title, album, songId?.toString(), fromApp, a, a + "|" + key(title), if (album.isBlank()) "" else a + "|" + key(album), length)
        }

        val out = ArrayList<StatsPlay>(scrobbles.size + appPlays.size)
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

    private class Count(val first: StatsPlay) {
        var plays = 0
        var app = 0
        var songId: Long? = null
        fun add(p: StatsPlay) {
            plays++
            if (p.fromApp) app++
            if (songId == null) songId = p.songId?.toLongOrNull()
        }
    }

    /** Stats for the plays at or after [fromSec]. [all] must be sorted by time (as [join] returns it). One pass. */
    fun compute(all: List<StatsPlay>, fromSec: Long, limit: Int = 10, recentCount: Int = 50): Result {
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
        fun top(counts: Map<String, Count>, name: (StatsPlay) -> String, detail: (StatsPlay) -> String): List<Entry> =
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
