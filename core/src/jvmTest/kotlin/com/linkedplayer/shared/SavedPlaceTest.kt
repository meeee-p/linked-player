package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedPlaceTest {
    private fun at(index: Int, gone: String) = SavedPlace.resumeAt("abcd".map { it !in gone }, index).let { it.index to it.same }

    @Test fun `a saved queue resumes at its song`() {
        assertEquals(2 to true, at(2, ""))
        assertEquals(1 to true, at(2, "a")) // a song before it is gone
        assertEquals(2 to true, at(2, "d"))
        assertEquals(2 to false, at(2, "c")) // it's gone itself: the next one left
        assertEquals(2 to false, at(3, "d")) // it was the last one
        assertEquals(3 to false, at(9, ""))
        assertEquals(0 to false, at(1, "abcd"))
    }
}
