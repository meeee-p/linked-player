package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkedStartTest {
    @Test fun linkedGroupsStartFromTheTop() {
        val g = listOf(listOf(2L, 3L, 4L))
        // Right before it already: start earlier.
        assertEquals(listOf(1L, 2, 3, 4, 5) to 1, LinkedStart.arrange(listOf(1L, 2, 3, 4, 5), 3, g))
        // Scattered (a list sorted by title): the earlier songs move in front of the tapped one.
        assertEquals(listOf(1L, 2, 3, 4, 5) to 1, LinkedStart.arrange(listOf(3L, 1, 4, 5, 2), 2, g))
        assertEquals(listOf(2L, 3, 5, 1) to 0, LinkedStart.arrange(listOf(3L, 5, 1, 2), 0, g))
        // First song, an unlinked song, or earlier songs not in the list: unchanged.
        assertEquals(listOf(1L, 2, 3) to 1, LinkedStart.arrange(listOf(1L, 2, 3), 1, g))
        assertEquals(listOf(1L, 5) to 1, LinkedStart.arrange(listOf(1L, 5), 1, g))
        assertEquals(listOf(4L, 9) to 0, LinkedStart.arrange(listOf(4L, 9), 0, g))
    }

    @Test fun groupLookupByFunction() {
        val groups = mapOf("b" to listOf("a", "b"), "a" to listOf("a", "b"))
        assertEquals(listOf("x", "a", "b") to 1, LinkedStart.arrange(listOf("x", "b", "a"), 1) { groups[it] })
    }

    @Test fun queuingBringsWholeGroups() {
        val groups = listOf(listOf("a1", "a2", "a3"), listOf("b1", "b2"))
        assertEquals(listOf("a1", "a2", "a3"), LinkedStart.withGroups(listOf("a2"), groups))
        assertEquals(listOf("x", "b1", "b2", "a1", "a2", "a3", "y"), LinkedStart.withGroups(listOf("x", "b2", "a3", "a1", "y"), groups))
        assertEquals(listOf("x"), LinkedStart.withGroups(listOf("x"), groups))
    }

    @Test fun sleepTimerStopsAtTheGroupsEnd() {
        val g = listOf("a1", "a2", "a3")
        assertEquals(false, LinkedStart.stopsAfter("a1", "a2", g))
        assertEquals(true, LinkedStart.stopsAfter("a3", "x", g))
        assertEquals(true, LinkedStart.stopsAfter("a2", "x", g)) // a3 isn't next: the group ends here
        assertEquals(true, LinkedStart.stopsAfter("a3", null, g))
        assertEquals(true, LinkedStart.stopsAfter("x", "a1", g))
    }
}
