package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedNamesTest {
    @Test fun autoNames() {
        assertEquals("Intro → Song", LinkedNames.auto(listOf("Intro", "Song")))
        assertEquals("One → … → Three", LinkedNames.auto(listOf("One", "Two", "Three")))
        assertEquals("Linked songs", LinkedNames.auto(emptyList()))
        assertEquals("Mine", LinkedNames.shown(" Mine ", listOf("A", "B")))
        assertEquals("A → B", LinkedNames.shown("  ", listOf("A", "B")))
    }

    @Test fun searchFindsNamesSongsAndArtists() {
        val titles = listOf("Shovel", "None Shall Pass")
        val artists = listOf("Aesop Rock", "Aesop Rock")
        assertTrue(LinkedNames.matches("none shall", null, titles, artists))
        assertTrue(LinkedNames.matches("aesop shovel", null, titles, artists))
        assertTrue(LinkedNames.matches("opener", "The Opener", titles, artists))
        assertFalse(LinkedNames.matches("opener", null, titles, artists))
        assertTrue(LinkedNames.matches("", null, titles, artists))
    }
}
