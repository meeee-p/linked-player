package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavidromeMirrorTest {
    private val M = NavidromeMirror
    private fun sp(id: String, name: String, songs: List<String>) = SyncPlaylist(id = id, name = name, songs = songs)

    @Test fun starsOnlyWhatIsMissingAndUnstarsOnlyItsOwn() {
        val data = SyncData(favorites = listOf("a", "b"), favoriteAlbums = listOf("x"))
        val plan = M.plan(data, starred = setOf("a", "c", "d"), starredAlbums = setOf("y"),
            lastSongs = setOf("a", "c"), lastAlbums = setOf("y"), server = emptyList(), written = emptyMap())
        assertEquals(listOf("b"), plan.star)
        assertEquals(listOf("c"), plan.unstar) // "d" was starred some other way: left alone
        assertEquals(listOf("x"), plan.starAlbums)
        assertEquals(listOf("y"), plan.unstarAlbums)
    }

    @Test fun playlistsAreMadeRenamedRewrittenAndDeleted() {
        val data = SyncData(playlists = listOf(sp("p1", "Road", listOf("a", "b")), sp("p2", "New", listOf("c")), sp("p3", "Same", listOf("d"))))
        val server = listOf(
            NavidromeMirror.ServerPlaylist("s1", "Old name", M.MARK + "p1", 1),
            NavidromeMirror.ServerPlaylist("s3", "Same", M.MARK + "p3", 1),
            NavidromeMirror.ServerPlaylist("s4", "Gone", M.MARK + "p4", 3),
            NavidromeMirror.ServerPlaylist("s5", "Someone's own", "", 9),
            NavidromeMirror.ServerPlaylist("s6", "Same", M.MARK + "p3", 1),
        )
        val plan = M.plan(data, emptySet(), emptySet(), emptySet(), emptySet(), server, mapOf("p3" to M.songsHash(listOf("d"))))
        assertEquals(listOf(NavidromeMirror.Write("s1", "p1", "Road", listOf("a", "b")), NavidromeMirror.Write(null, "p2", "New", listOf("c"))), plan.writes)
        assertEquals(listOf("s1" to "Road"), plan.renames)
        assertEquals(setOf("s6", "s4"), plan.deletes.toSet())
    }

    @Test fun nothingToDoWhenAllMatches() {
        val data = SyncData(favorites = listOf("a"), playlists = listOf(sp("p1", "A", listOf("a"))))
        val plan = M.plan(data, setOf("a"), emptySet(), setOf("a"), emptySet(),
            listOf(NavidromeMirror.ServerPlaylist("s1", "A", M.MARK + "p1", 1)), mapOf("p1" to M.songsHash(listOf("a"))))
        assertTrue(plan.isEmpty)
        assertTrue(M.songsHash(listOf("ab", "c")) != M.songsHash(listOf("a", "bc")))
    }
}
