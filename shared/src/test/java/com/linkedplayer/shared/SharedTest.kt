package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class SharedTest {
    data class S(val id: Long, val artist: String)

    @Test fun linkedShuffleKeepsGroupsWholeAndOrdered() {
        val items = (1L..40L).map { S(it, "A${it % 5}") }
        val groups = listOf(listOf(7L, 3L, 9L), listOf(30L, 31L), listOf(500L, 12L), listOf(3L, 4L)) // 3 is already in the first group
        for (smart in listOf(false, true)) repeat(300) { seed ->
            val ids = linkedShuffle(items, groups, { it.id }, { it.artist }, smart, Random(seed)).map { it.id }
            assertEquals(items.map { it.id }, ids.sorted())
            for (g in listOf(listOf(7L, 3L, 9L), listOf(30L, 31L), listOf(12L))) {
                val start = ids.indexOf(g.first())
                assertEquals(g, ids.subList(start, start + g.size))
            }
        }
    }

    @Test fun framingRoundTripsAndReportsFailure() {
        val payload = ByteArray(200_000) { (it % 251).toByte() }
        val wire = ByteArrayOutputStream()
        Framing.send(payload, wire)
        val got = ByteArrayOutputStream()
        Framing.receive(ByteArrayInputStream(wire.toByteArray()), got)
        assertEquals(payload.toList(), got.toByteArray().toList())

        val failed = ByteArrayOutputStream()
        Framing.fail(failed, "Server said 500")
        val error = runCatching { Framing.receive(ByteArrayInputStream(failed.toByteArray()), ByteArrayOutputStream()) }.exceptionOrNull()
        assertEquals("Server said 500", error?.message)

        // Cut off mid-way: never accepted as complete.
        val cut = wire.toByteArray().copyOf(70_000)
        val cutError = runCatching { Framing.receive(ByteArrayInputStream(cut), ByteArrayOutputStream()) }.exceptionOrNull()
        assertEquals(true, cutError != null)
    }

    @Test fun namesAndCounts() {
        assertEquals("beatles", nameKey("The Beatles"))
        assertEquals("the", nameKey("The"))
        assertEquals("1 song", songCount(1))
        assertEquals("2 plays", playCount(2))
    }

    @Test fun playRule() {
        assertEquals(false, countsAsPlay(100_000, 30_000))   // too short to count at all
        assertEquals(false, countsAsPlay(59_000, 120_000))  // not half yet
        assertEquals(true, countsAsPlay(60_000, 120_000))   // half
        assertEquals(true, countsAsPlay(240_000, 1_200_000)) // 4 minutes of a long song
        assertEquals(false, countsAsPlay(500_000, -1))       // unknown length
    }
}
