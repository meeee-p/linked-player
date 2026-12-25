package com.linkedplayer.app

import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.stats.CombinedStats
import com.linkedplayer.app.stats.PlayLog
import com.linkedplayer.app.stats.ScrobbleHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedStatsTest {
    private fun song(id: Long, title: String, artist: String) =
        Song(id = id, title = title, artist = artist, album = "Album", durationMs = 200_000, albumId = 1)

    private val a = song(1, "Intro", "Band")
    private val b = song(2, "Outro", "Band")
    private val songs = listOf(a, b).associateBy { it.id }
    private fun find(artist: String, title: String) = listOf(a, b).firstOrNull { it.artist == artist && it.title == title }

    @Test fun scrobbleAtTheSameTimeAsAnAppPlayComesFromTheApp() {
        val scrobbles = listOf(
            ScrobbleHistory.Scrobble(1_000, "Band", "Intro", "Album"),   // played in Linked Player
            ScrobbleHistory.Scrobble(2_000, "Band", "Outro", "Album"),   // another app
            ScrobbleHistory.Scrobble(3_000, "Other", "Song", "X"),       // another app, not in library
        )
        val app = listOf(PlayLog.Entry(1, 1_002, 200))
        val plays = CombinedStats.join(scrobbles, app, songs::get, ::find)
        assertEquals(3, plays.size)
        assertTrue(plays[0].fromApp)
        assertFalse(plays[1].fromApp)
        assertEquals("2", plays[1].songId)
        assertEquals(null, plays[2].songId)
    }

    @Test fun appPlaysThatWereNeverScrobbledStillCount() {
        val app = listOf(PlayLog.Entry(2, 5_000, 200), PlayLog.Entry(1, 9_000, 200))
        val plays = CombinedStats.join(emptyList(), app, songs::get, ::find)
        assertEquals(listOf("Outro", "Intro"), plays.map { it.title })
        assertTrue(plays.all { it.fromApp })
    }

    @Test fun oneAppPlayMatchesOneScrobbleOnly() {
        val scrobbles = listOf(ScrobbleHistory.Scrobble(1_000, "Band", "Intro", ""), ScrobbleHistory.Scrobble(1_001, "Band", "Intro", ""))
        val plays = CombinedStats.join(scrobbles, listOf(PlayLog.Entry(1, 1_000, 200)), songs::get, ::find)
        assertEquals(1, plays.count { it.fromApp })
    }

    @Test fun topListsAndAppShare() {
        val scrobbles = (1..5L).map { ScrobbleHistory.Scrobble(it * 1000, "Band", "Intro", "Album") } +
            ScrobbleHistory.Scrobble(9_000, "Band", "Outro", "Album")
        val app = listOf(PlayLog.Entry(1, 1_000, 200), PlayLog.Entry(1, 2_000, 200))
        val r = CombinedStats.compute(CombinedStats.join(scrobbles, app, songs::get, ::find), fromSec = 0)
        assertEquals(6, r.plays)
        assertEquals(2, r.appPlays)
        assertEquals("Intro", r.topSongs.first().name)
        assertEquals(5, r.topSongs.first().plays)
        assertEquals(2, r.topSongs.first().appPlays)
        assertEquals(1, r.artistCount)
        assertEquals("Outro", r.recent.first().title) // newest first
    }

    @Test fun periodCountsOnlyItsPlays() {
        val scrobbles = (1..10L).map { ScrobbleHistory.Scrobble(it * 1000, "Band", if (it % 2 == 0L) "Intro" else "Outro", "Album") }
        val all = CombinedStats.join(scrobbles, emptyList(), songs::get, ::find)
        val r = CombinedStats.compute(all, fromSec = 6_000)
        assertEquals(5, r.plays) // 6000..10000
        assertEquals(10_000L, r.recent.first().time)
        assertEquals(6_000L, r.recent.last().time)
        assertEquals(0, CombinedStats.compute(all, fromSec = 99_000).plays)
    }

    @Test fun aLongHistoryIsQuick() {
        val artists = (1..500).map { "Artist $it" }
        val scrobbles = (1..200_000L).map { ScrobbleHistory.Scrobble(it, artists[(it % 500).toInt()], "Song ${it % 3000}", "Album ${it % 800}") }
        val started = System.nanoTime()
        val all = CombinedStats.join(scrobbles, emptyList(), songs::get, ::find)
        val r = CombinedStats.compute(all, fromSec = 0)
        val seconds = (System.nanoTime() - started) / 1e9
        assertEquals(200_000, r.plays)
        assertTrue("took $seconds s", seconds < 20)
    }
}
