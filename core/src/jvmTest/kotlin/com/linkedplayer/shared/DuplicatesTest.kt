package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicatesTest {
    private fun i(id: String, t: String, a: String, al: String = "X", s: Int = 200) = Duplicates.Item(id, t, a, al, s)

    @Test fun remastersAreDuplicatesLiveIsNot() {
        val g = Duplicates.find(listOf(
            i("1", "Heroes", "David Bowie", "Heroes"),
            i("2", "Heroes (2017 Remaster)", "David Bowie", "Best Of", 201),
            i("3", "Heroes - Live", "David Bowie", "Live", 202),
            i("4", "Heroes", "Someone Else"),
        ))
        assertEquals(1, g.size)
        assertEquals(listOf("1", "2"), g[0].ids)
        assertEquals(false, g[0].sameAlbum)
    }

    @Test fun lengthsFarApartAreDifferentRecordings() {
        val g = Duplicates.find(listOf(i("1", "Song", "A", s = 180), i("2", "Song", "A", s = 182), i("3", "Song", "A", s = 300), i("4", "Song", "A", s = 301)))
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4")), g.map { it.ids })
        assertTrue(g.all { it.sameAlbum })
    }

    @Test fun featuredArtistsAndTheCountAsTheSame() {
        val g = Duplicates.find(listOf(i("1", "Hello", "The Band feat. Guest"), i("2", "hello!", "Band")))
        assertEquals(1, g.size)
        assertEquals("heroes", Duplicates.titleKey("Heroes [Remastered]"))
        assertTrue(Duplicates.isVariant("Heroes - Live at Wembley"))
    }
}
