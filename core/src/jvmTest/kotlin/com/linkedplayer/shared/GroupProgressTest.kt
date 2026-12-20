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

    @Test fun unknownLengthsTakeNoRoom() {
        val l = listOf(60_000L, 0L, 60_000L)
        assertEquals(0.5, GroupProgress.fraction(l, 2, 0), 1e-9)
        assertEquals(GroupProgress.Spot(2, 0), GroupProgress.spotAt(l, 0.5))
        assertEquals(0.0, GroupProgress.fraction(listOf(0L, 0L), 1, 10), 1e-9)
        assertEquals(GroupProgress.Spot(0, 0), GroupProgress.spotAt(emptyList(), 0.7))
    }
}
