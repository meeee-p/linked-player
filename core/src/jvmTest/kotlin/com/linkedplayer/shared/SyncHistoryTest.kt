package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncHistoryTest {
    @Test fun namesAndDays() {
        assertEquals("Linked Player sync history (2026-12-04)", SyncHistory.nameFor("2026-12-04"))
        assertEquals("2026-12-04", SyncHistory.dayOf("Linked Player sync history (2026-12-04)"))
        assertNull(SyncHistory.dayOf("Linked Player sync data (don't edit or delete)"))
        assertNull(SyncHistory.dayOf("Linked Player sync history (soon)"))
    }

    @Test fun keepsTheNewestWeek() {
        val names = (1..9).associate { SyncHistory.nameFor("2026-12-0$it") to "id$it" } + ("My playlist" to "x")
        assertEquals(listOf("id2", "id1"), SyncHistory.outdated(names))
        assertEquals("id9", SyncHistory.days(names).first().first)
    }

    @Test fun restoringAPlaylistAddsBackWhatWasLost() {
        val then = SyncData(playlists = listOf(SyncPlaylist("p", "Road", songs = listOf("a", "b", "c", "d"), groups = listOf(SyncGroup("g", listOf("b", "c"))))))
        val now = SyncData(playlists = listOf(SyncPlaylist("p", "Road trip", songs = listOf("a", "e"))))
        val r = SyncHistory.restorePlaylist(now, then, "p").playlists.single()
        assertEquals(listOf("a", "b", "c", "d", "e"), r.songs)
        assertEquals("Road trip", r.name)
        assertEquals(listOf(listOf("b", "c")), r.groups.map { it.songs })
        val cmp = SyncHistory.compare(now, then).single()
        assertEquals(3, cmp.missingNow)
    }

    @Test fun aDeletedPlaylistComesBack() {
        val then = SyncData(playlists = listOf(SyncPlaylist("p", "Gone", songs = listOf("a"))))
        val r = SyncHistory.restorePlaylist(SyncData(), then, "p")
        assertEquals(listOf("Gone"), r.playlists.map { it.name })
        assertEquals(true, SyncHistory.compare(SyncData(), then).single().deleted)
    }

    @Test fun favoritesComeBackAfterTheCurrentOnes() {
        val r = SyncHistory.restoreFavorites(SyncData(favorites = listOf("x", "a")), SyncData(favorites = listOf("a", "b", "c")))
        assertEquals(listOf("x", "a", "b", "c"), r.favorites)
        assertEquals(2, SyncHistory.missingFavorites(SyncData(favorites = listOf("a")), SyncData(favorites = listOf("a", "b", "c"))))
    }
}
