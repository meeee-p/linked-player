package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkedMoveTest {
    @Test fun movingInAPlaylistKeepsBlocksWhole() {
        val g = mapOf(2L to "a", 3L to "a", 4L to "a", 6L to "b", 7L to "b")
        val f = { id: Long -> g[id] }
        val ids = listOf(1L, 2, 3, 4, 5, 6, 7, 8)
        assertEquals(listOf(2L, 3, 4, 1, 5, 6, 7, 8), LinkedMove.move(ids, 1, 4, f))
        assertEquals(listOf(1L, 5, 2, 3, 4, 6, 7, 8), LinkedMove.move(ids, 3, 5, f))
        assertEquals(listOf(1L, 5, 6, 7, 2, 3, 4, 8), LinkedMove.move(ids, 2, 7, f))
        assertEquals(ids, LinkedMove.move(ids, 2, 4, f))
        assertEquals(setOf(4L, 5, 7, 8), LinkedMove.dropTargets(ids, 1, f))
        assertEquals(setOf(2L, 3, 4), LinkedMove.companions(ids, 3, f))
        assertEquals(listOf(0..0, 1..3, 4..4, 5..6, 7..7), LinkedMove.blocks(ids, f))
        // Dragging a whole block onto the first song of the next block moves it past that block.
        assertEquals(listOf(1L, 5, 2, 3, 4, 6, 7, 8), LinkedMove.move(ids, 2, 5, f))
        assertEquals(listOf(1L, 6, 7, 2, 3, 4, 5, 8), LinkedMove.move(ids, 6, 2, f))
    }
}
