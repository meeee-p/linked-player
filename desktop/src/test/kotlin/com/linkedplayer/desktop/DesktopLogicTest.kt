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

    @Test
    fun linkedBlocksMoveWholeAndPlayFromTheTop() {
        val g = mapOf("2" to "a", "3" to "a", "4" to "a", "6" to "b", "7" to "b")
        val f = { id: String -> g[id] }
        val ids = listOf("1", "2", "3", "4", "5", "6", "7", "8")
        assertEquals(listOf(0..0, 1..3, 4..4, 5..6, 7..7), LinkedBlocks.blocks(ids, f))
        assertEquals(listOf("1", "5", "2", "3", "4", "6", "7", "8"), LinkedBlocks.move(ids, "2", "5", f))
        assertEquals(listOf("1", "6", "7", "2", "3", "4", "5", "8"), LinkedBlocks.move(ids, "6", "2", f))
        val group = { id: String -> if (id in listOf("2", "3", "4")) listOf("2", "3", "4") else null }
        assertEquals(ids to 1, LinkedBlocks.arrange(ids, 3, group))
        assertEquals(listOf("1", "2", "3", "4", "5") to 1, LinkedBlocks.arrange(listOf("3", "1", "4", "5", "2"), 2, group))
        assertEquals(0xFFFF9500.toInt(), HexColor.parse("#ff9500"))
        assertEquals(null, HexColor.parse("nope"))
        assertEquals("#FF9500", HexColor.format(0xFFFF9500.toInt()))
    }
}
