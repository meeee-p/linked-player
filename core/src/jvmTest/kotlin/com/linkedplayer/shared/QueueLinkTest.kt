package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueLinkTest {
    @Test fun gathersAfterTheFirstPicked() {
        // a b c d e: pick b, then e, then d -> a b e d c
        assertEquals(listOf("a", "b", "e", "d", "c"), QueueLink.gather(listOf("a", "b", "c", "d", "e"), listOf(1, 4, 3)))
    }

    @Test fun pickedBeforeTheFirstMovesDown() {
        // pick d then a -> b c d a e
        assertEquals(listOf("b", "c", "d", "a", "e"), QueueLink.gather(listOf("a", "b", "c", "d", "e"), listOf(3, 0)))
    }

    @Test fun ignoresRepeatsAndOutOfRange() {
        assertEquals(listOf(0, 2, 1), QueueLink.gather(listOf(0, 1, 2), listOf(0, 2, 2, 9)))
        assertEquals(listOf(0, 1, 2), QueueLink.gather(listOf(0, 1, 2), listOf(1)))
    }
}
