package com.linkedplayer.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsEngineTest {
    private fun play(t: Long, artist: String, title: String, app: Boolean = true, length: Long = 200) =
        CombinedStats.Play(t, artist, title, "Album", 1L, app, artist.lowercase(), artist.lowercase() + "|" + title.lowercase(), artist.lowercase() + "|album", length)

    private val day = 86_400L

    @Test
    fun summaryCountsThePeriodOnly() {
        // Day 10 (a Sunday, 1970-01-11) and day 11 (Monday), in UTC.
        val all = listOf(
            play(10 * day + 3600, "A", "one"),
            play(11 * day + 7200, "A", "two", app = false),
            play(11 * day + 7300, "B", "three"),
        )
        val s = StatsEngine.summary(all, from = 11 * day, now = 12 * day, offset = 0)
        assertEquals(2, s.plays)
        assertEquals(1, s.appPlays)
        assertEquals(2, s.artists)
        assertEquals(400L, s.seconds)
        // Monday at 2 AM.
        assertEquals(2, s.heat[0][2])
        assertEquals(2, s.busiestDayPlays)
        // B was never heard before day 11; A was.
        assertEquals(listOf("B"), s.discoveries.map { it.name })
    }

    @Test
    fun streaksCountDaysInARow() {
        val all = listOf(1L, 2L, 3L, 7L, 8L).map { play(it * day + 100, "A", "x$it") }
        val s = StatsEngine.streaks(all, now = 8 * day + 500, offset = 0)
        assertEquals(3, s.longest)
        assertEquals(2, s.current)
        val gone = StatsEngine.streaks(all, now = 20 * day, offset = 0)
        assertEquals(0, gone.current)
    }

    @Test
    fun detailOfAnArtist() {
        val all = listOf(play(day, "A", "one"), play(2 * day, "B", "two"), play(3 * day, "A", "one"), play(4 * day, "A", "three"))
        val d = StatsEngine.detail(all, StatsEngine.Kind.Artist, "a", now = 5 * day)
        assertEquals(3, d.plays)
        assertEquals(day, d.first)
        assertEquals(4 * day, d.last)
        assertEquals("one", d.topSongs.first().name)
        assertEquals(2, d.topSongs.first().plays)
        assertTrue(d.buckets.sumOf { it.plays } == 3)
    }
}
