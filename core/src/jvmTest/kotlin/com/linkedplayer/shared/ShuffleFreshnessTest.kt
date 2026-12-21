package com.linkedplayer.shared

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuffleFreshnessTest {
    private val now = 1_800_000_000L
    private val day = 86_400L

    @Test
    fun weightGrowsByOneEachMonth() {
        assertEquals(1.0, ShuffleFreshness.weight(now, now), 1e-9)
        assertEquals(2.0, ShuffleFreshness.weight(now - 30 * day, now), 1e-9)
        assertEquals(1.0 + 365.0 / 30, ShuffleFreshness.weight(0, now), 1e-9)
        // Longer ago than a year counts as a year; a time in the future as today.
        assertEquals(ShuffleFreshness.weight(0, now), ShuffleFreshness.weight(now - 900 * day, now), 1e-9)
        assertEquals(1.0, ShuffleFreshness.weight(now + day, now), 1e-9)
    }

    @Test
    fun smartShuffleKeepsEverySongAndGroup() {
        val items = (1L..30L).toList()
        val groups = listOf(listOf(5L, 3L, 9L), listOf(20L, 21L))
        val last = { i: Long -> if (i % 2 == 0L) now else 0L }
        repeat(50) { seed ->
            val out = linkedShuffle(items, groups, { it }, { "A${it % 4}" }, smart = true, random = Random(seed), lastPlayedSec = last, nowSec = now)
            assertEquals(items, out.sorted())
            val a = out.indexOf(5L)
            assertEquals(listOf(5L, 3L, 9L), out.subList(a, a + 3))
            val b = out.indexOf(20L)
            assertEquals(listOf(20L, 21L), out.subList(b, b + 2))
        }
    }

    /** Songs heard long ago land in the first half more often than songs heard today. */
    @Test
    fun smartShuffleLeansTowardsSongsNotHeardInAWhile() {
        // One artist (the order inside an artist) and one artist per song (artists' start).
        for (artistOf in listOf({ _: Long -> "Same" }, { i: Long -> "A$i" })) {
            val items = (1L..20L).toList()
            val old = items.filter { it > 10 }.toSet()
            val last = { i: Long -> if (i in old) now - 400 * day else now - day }
            var oldEarly = 0
            val runs = 400
            repeat(runs) { seed ->
                val out = linkedShuffle(items, emptyList(), { it }, artistOf, smart = true, random = Random(seed), lastPlayedSec = last, nowSec = now)
                oldEarly += out.take(10).count { it in old }
            }
            val share = oldEarly.toDouble() / (runs * 10)
            assertTrue("old songs made up $share of the first half", share > 0.7)
            // Still random: the recently heard songs aren't shut out of the first half.
            assertTrue("old songs made up $share of the first half", share < 0.99)
        }
    }

    @Test
    fun withoutPlayTimesSmartShuffleIsUnchanged() {
        val items = (1L..25L).toList()
        val before = linkedShuffle(items, emptyList(), { it }, { "A${it % 3}" }, smart = true, random = Random(7))
        val equal = linkedShuffle(items, emptyList(), { it }, { "A${it % 3}" }, smart = true, random = Random(7), lastPlayedSec = null)
        assertEquals(before, equal)
    }
}
