package com.linkedplayer.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopLogicTest {
    @Test
    fun draggedSongBringsItsLinkedSongs() {
        // b and c are linked (b then c); c was dragged to the top.
        val order = listOf("c", "a", "b", "d")
        assertEquals(listOf("b", "c", "a", "d"), gatherGroup(order, "c", listOf("b", "c")))
        // b dragged to the end: c follows it.
        assertEquals(listOf("a", "d", "b", "c"), gatherGroup(listOf("a", "c", "d", "b"), "b", listOf("b", "c")))
    }

    @Test
    fun songsOutsideAGroupStayPut() {
        val order = listOf("a", "b", "c")
        assertEquals(order, gatherGroup(order, "a", listOf("x", "y")))
        assertEquals(order, gatherGroup(order, "b", listOf("b", "z")))
    }

    @Test
    fun lettersFileUnderTheRightLetter() {
        assertEquals("B", indexLetter("The Beatles"))
        assertEquals("E", indexLetter("Édith Piaf"))
        assertEquals("#", indexLetter("2Pac"))
    }
}
