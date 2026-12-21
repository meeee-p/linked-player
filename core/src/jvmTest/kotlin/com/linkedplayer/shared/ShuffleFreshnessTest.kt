package com.linkedplayer.shared

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuffleFreshnessTest {
    @Test
    fun rankIsTheShareHeardMoreRecently() {
        // 0 = never played: nothing is older, so it ranks 1, like the song heard longest ago.
        val r = ShuffleFreshness.rank(listOf(0L, 0L, 100L, 200L))
        assertEquals(1.0, r[0], 1e-9)
        assertEquals(1.0, r[1], 1e-9)
        assertEquals(1.0 / 3, r[2], 1e-9)
        assertEquals(0.0, r[3], 1e-9)
        assertEquals(listOf(0.0, 1.0, 0.5), ShuffleFreshness.rank(listOf(300L, 100L, 200L)))
        assertEquals(listOf(1.0), ShuffleFreshness.rank(listOf(5L)))
        assertEquals(1.0, ShuffleFreshness.weight(0.0), 1e-9)
        assertEquals(1001.0, ShuffleFreshness.weight(1.0), 1e-9)
        assertTrue(ShuffleFreshness.weight(0.5) < 17)
    }

    @Test
    fun smartShuffleKeepsEverySongAndGroup() {
        val items = (1L..30L).toList()
        val groups = listOf(listOf(5L, 3L, 9L), listOf(20L, 21L))
        val last = { i: Long -> if (i % 2 == 0L) 1000L + i else 0L }
        repeat(50) { seed ->
            val out = linkedShuffle(items, groups, { it }, { "A${it % 4}" }, smart = true, random = Random(seed), lastPlayedSec = last)
            assertEquals(items, out.sorted())
            val a = out.indexOf(5L)
            assertEquals(listOf(5L, 3L, 9L), out.subList(a, a + 3))
            val b = out.indexOf(20L)
            assertEquals(listOf(20L, 21L), out.subList(b, b + 2))
        }
    }

    @Test
    fun songsNotHeardInAWhileComeFirstButTheOrderStillChanges() {
        val items = (1L..20L).toList()
        val old = items.filter { it > 10 }.toSet()
        val last = { i: Long -> if (i in old) 1_000L else 9_000L }
        val firsts = HashSet<Long>()
        var oldEarly = 0
        repeat(200) { seed ->
            val out = linkedShuffle(items, emptyList(), { it }, { "A$it" }, smart = true, random = Random(seed), lastPlayedSec = last)
            oldEarly += out.take(10).count { it in old }
            firsts.add(out.first())
        }
        assertTrue("old songs made up ${oldEarly / 2000.0} of the first half", oldEarly > 2000 * 0.9)
        assertTrue("only ${firsts.size} different first songs", firsts.size >= 8)
    }

    @Test
    fun artistsStaySpreadAndBigArtistsKeepTheirShare() {
        // One artist has 40 of 100 songs; everything is equally fresh.
        val items = (1L..100L).toList()
        val artist = { i: Long -> if (i <= 40) "Big" else "A$i" }
        var bigEarly = 0
        repeat(100) { seed ->
            val out = linkedShuffle(items, emptyList(), { it }, artist, smart = true, random = Random(seed), lastPlayedSec = { 0L })
            assertEquals(items, out.sorted())
            // Never the same artist twice in a row while others are left.
            for (j in 0 until 59) assertTrue(artist(out[j]) != artist(out[j + 1]) || artist(out[j]) == "Big" && out.drop(j).all { artist(it) == "Big" })
            bigEarly += out.take(25).count { artist(it) == "Big" }
        }
        val share = bigEarly / 2500.0
        assertTrue("the big artist had $share of the first quarter", share in 0.25..0.55)
    }

    /** The owner's case: a long playlist, shuffled again after 150 songs each time. */
    @Test
    fun aLongPlaylistComesRoundWhenReshuffledOften() {
        val n = 1000
        val per = 150
        val random = Random(1)
        // Some artists with many songs, many with one.
        val artistOf = HashMap<Long, String>()
        var id = 0L
        var a = 0
        while (id < n) {
            repeat(maxOf(1, (40 / Math.pow(a + 1.0, 0.8)).toInt())) { if (id < n) artistOf[id++] = "A$a" }
            a++
        }
        val items = (0L until n).toList()
        val last = HashMap<Long, Long>()
        var allHeardAfter = -1
        var longestWait = 0
        for (round in 1..40) {
            val out = linkedShuffle(items, emptyList(), { it }, { artistOf.getValue(it) }, smart = true, random = random, lastPlayedSec = { last[it] ?: 0L })
            out.take(per).forEach { last[it] = round.toLong() }
            if (allHeardAfter < 0 && last.size == n) allHeardAfter = round
            if (round > 20) longestWait = maxOf(longestWait, items.maxOf { round - (last[it] ?: 0L) }.toInt())
        }
        // At least 7 shuffles are needed; a plain shuffle needs about 38 and leaves songs waiting far longer.
        assertTrue("all heard after $allHeardAfter shuffles", allHeardAfter in 7..16)
        assertTrue("a song waited $longestWait shuffles", longestWait <= 16)
    }

    @Test
    fun withoutPlayTimesSmartShuffleIsUnchanged() {
        val items = (1L..25L).toList()
        val before = linkedShuffle(items, emptyList(), { it }, { "A${it % 3}" }, smart = true, random = Random(7))
        val equal = linkedShuffle(items, emptyList(), { it }, { "A${it % 3}" }, smart = true, random = Random(7), lastPlayedSec = null)
        assertEquals(before, equal)
    }
}
