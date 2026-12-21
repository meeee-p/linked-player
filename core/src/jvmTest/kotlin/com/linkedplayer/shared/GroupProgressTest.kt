package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupProgressTest {
    private val lengths = listOf(60_000L, 120_000L, 60_000L)

    @Test fun fractionCountsEarlierSongs() {
        assertEquals(0.0, GroupProgress.fraction(lengths, 0, 0), 1e-9)
        assertEquals(0.25, GroupProgress.fraction(lengths, 1, 0), 1e-9)
        assertEquals(0.5, GroupProgress.fraction(lengths, 1, 60_000), 1e-9)
        assertEquals(1.0, GroupProgress.fraction(lengths, 2, 60_000), 1e-9)
        // A position past the song's length doesn't run into the next one.
        assertEquals(0.25, GroupProgress.fraction(lengths, 0, 500_000), 1e-9)
    }

    @Test fun spotFindsTheSongAndPosition() {
        assertEquals(GroupProgress.Spot(0, 0), GroupProgress.spotAt(lengths, 0.0))
        assertEquals(GroupProgress.Spot(1, 0), GroupProgress.spotAt(lengths, 0.25))
        assertEquals(GroupProgress.Spot(1, 60_000), GroupProgress.spotAt(lengths, 0.5))
        assertEquals(GroupProgress.Spot(2, 59_000), GroupProgress.spotAt(lengths, 1.0))
    }

    @Test fun queueRunIsTheGroupsSongsTogether() {
        val g = listOf("a1", "a2", "a3")
        // The whole group, wherever the playing song is in it.
        assertEquals(1..3, GroupProgress.queueRun(listOf("x", "a1", "a2", "a3", "y"), 1, g))
        assertEquals(1..3, GroupProgress.queueRun(listOf("x", "a1", "a2", "a3", "y"), 3, g))
        // Only some of the group queued together.
        assertEquals(0..1, GroupProgress.queueRun(listOf("a2", "a3", "y"), 1, g))
        // Some songs left out, still in order.
        assertEquals(0..1, GroupProgress.queueRun(listOf("a1", "a3"), 0, g))
        // Out of the group's order (moved around in Up Next): not played as the group.
        assertEquals(null, GroupProgress.queueRun(listOf("a2", "a1"), 0, g))
        // Apart in the queue: no bar.
        assertEquals(null, GroupProgress.queueRun(listOf("a1", "x", "a2"), 0, g))
        assertEquals(null, GroupProgress.queueRun(listOf("a1", "x", "a2"), 1, g))
        // The same song twice in a row counts once.
        assertEquals(null, GroupProgress.queueRun(listOf("a1", "a1"), 1, g))
        assertEquals(1..3, GroupProgress.queueRun(listOf("a1", "a1", "a2", "a3"), 2, g))
        // Two plays of the group back to back are two runs.
        assertEquals(0..2, GroupProgress.queueRun(listOf("a1", "a2", "a3", "a1", "a2", "a3"), 1, g))
        assertEquals(3..5, GroupProgress.queueRun(listOf("a1", "a2", "a3", "a1", "a2", "a3"), 4, g))
        assertEquals(null, GroupProgress.queueRun(listOf("a1"), 5, g))
    }

    @Test fun unknownLengthsTakeNoRoom() {
        val l = listOf(60_000L, 0L, 60_000L)
        assertEquals(0.5, GroupProgress.fraction(l, 2, 0), 1e-9)
        assertEquals(GroupProgress.Spot(2, 0), GroupProgress.spotAt(l, 0.5))
        assertEquals(0.0, GroupProgress.fraction(listOf(0L, 0L), 1, 10), 1e-9)
        assertEquals(GroupProgress.Spot(0, 0), GroupProgress.spotAt(emptyList(), 0.7))
    }
}
