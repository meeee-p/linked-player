package com.linkedplayer.app

import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.IdMatcher
import com.linkedplayer.app.library.LibraryContents
import com.linkedplayer.app.library.LibraryData
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.player.QueueOrder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Up Next shuffle, hiding server copies of phone songs, moving a backup to another phone, and
 * reading the pre-1.61 library format (still used inside backups).
 */
class LibraryLogicTest {
    private fun song(id: Long, title: String = "Song $id", artist: String = "Artist", album: String = "Album", albumId: Long = 1, durationMs: Long = 200_000) =
        Song(id = id, title = title, artist = artist, album = album, durationMs = durationMs, albumId = albumId)

    // ---- Up Next shuffle ----

    @Test fun shuffleKeepsTheRestOfThePlayingGroupNext() {
        val upcoming = (2L..10L).map { song(it) }
        val groups = listOf(LinkGroup("g", listOf(1, 2, 3)), LinkGroup("h", listOf(8, 9)))
        // Playing song 1: songs 2 and 3 stay right after it, in order; the rest goes through the shuffle.
        val out = QueueOrder.plan(1, upcoming, groups) { it.reversed() }
        assertEquals(listOf(2L, 3L, 10L, 9L, 8L, 7L, 6L, 5L, 4L), out.map { it.id })
    }

    @Test fun shuffleWithoutAGroupShufflesEverything() {
        val upcoming = (2L..6L).map { song(it) }
        val out = QueueOrder.plan(1, upcoming, emptyList()) { it.reversed() }
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L), out.map { it.id })
        // The last song of a group has nothing left to keep.
        val last = QueueOrder.plan(3, upcoming, listOf(LinkGroup("g", listOf(1, 2, 3)))) { it }
        assertEquals(upcoming, last)
    }

    @Test fun shuffleOffRestoresTheQueuedOrder() {
        val upcoming = listOf(song(4), song(2), song(-50), song(3), song(77))
        // Server song -60 was queued, and is now shown as its phone copy, song 3.
        val original = listOf("1", "2", "-60", "4", "-50")
        val canonical = { id: Long -> if (id == -60L) 3L else id }
        val out = QueueOrder.queuedOrder(upcoming, original, canonical)
        assertEquals(listOf(2L, 3L, 4L, -50L, 77L), out.map { it.id }) // 77 wasn't queued: last
    }

    // ---- Hiding server copies of phone songs ----

    @Test fun serverCopiesOfPhoneSongsAreHidden() {
        val phone = listOf(
            song(1, "Intro", "The Band", "First", albumId = 10),
            song(2, "Café", "The Band", "First", albumId = 10),
        )
        val server = listOf(
            song(-1, "intro", "Band", "first", albumId = -100), // same song, different case, no "The"
            song(-2, "Cafe!", "The Band", "First", albumId = -100, durationMs = 203_000), // accents, punctuation, 3 s longer
            song(-3, "Outro", "The Band", "First", albumId = -100), // only on the server: joins the phone album
            song(-4, "Intro", "Someone Else", "First", albumId = -200), // different artist: kept
            song(-5, "Café", "The Band", "First", albumId = -100, durationMs = 260_000), // a minute longer: another version
        )
        val (merged, hidden) = Dedup.merge(phone, server)
        assertEquals(2, hidden)
        assertEquals(setOf(1L, 2L, -3L, -4L, -5L), merged.map { it.id }.toSet())
        assertEquals(10L, merged.first { it.id == -3L }.albumId)
        assertEquals(mapOf(-1L to 1L, -2L to 2L), Dedup.phoneCopy)
        assertEquals(1L, Dedup.canonical(-1))
        assertEquals(-3L, Dedup.canonical(-3))
        assertEquals(-2L, Dedup.serverCopyOf(2))
        // Nothing to merge: the maps are cleared, not left over from last time.
        Dedup.merge(phone, emptyList())
        assertTrue(Dedup.phoneCopy.isEmpty())
        assertEquals(null, Dedup.serverCopyOf(2))
    }

    // ---- Restoring a backup on another phone ----

    @Test fun backupIdsMoveToTheSongsOnThisPhone() {
        val old = listOf(song(100, "One"), song(101, "Two"), song(102, "Gone"), song(103, "Kept"))
        val oldKeys = old.associate { it.id to IdMatcher.songKey(it) }
        val oldAlbums = mapOf(1L to IdMatcher.albumKey(old[0]))
        val now = listOf(
            song(5, "one", albumId = 7), // same song, new id
            song(6, "TWO", albumId = 7),
            song(102, "Something Else", albumId = 7), // id 102 now belongs to another song
            song(103, "Kept", albumId = 7),
        )
        val ids = IdMatcher.build(oldKeys, oldAlbums, now)
        assertEquals(5L, ids.song(100))
        assertEquals(6L, ids.song(101))
        assertFalse("must not turn into the other song", ids.song(102) == 102L)
        assertEquals(103L, ids.song(103))
        assertEquals(-9L, ids.song(-9)) // server songs never move
        assertEquals(7L, ids.album(1))

        val lib = LibraryContents(
            favorites = listOf(100, -9, 101),
            favoriteAlbums = setOf(1L),
            groups = listOf(LinkGroup("g", listOf(100, 101))),
            playlists = listOf(Playlist("p", "Mix", listOf(101, 100), listOf(LinkGroup("pg", listOf(101, 100))))),
        )
        val moved = ids.library(lib)
        assertEquals(listOf(5L, -9L, 6L), moved.favorites)
        assertEquals(setOf(7L), moved.favoriteAlbums)
        assertEquals(listOf(5L, 6L), moved.groups[0].songIds)
        assertEquals(listOf(6L, 5L), moved.playlists[0].songIds)
        assertEquals(listOf(6L, 5L), moved.playlists[0].groups[0].songIds)

        assertEquals("5,10,200\n-9,20,0\n6,30,180", ids.playLog("100,10,200\n-9,20,0\n101,30,180"))
        val stats = JSONObject(ids.prefsValue("plays", "stats", """{"100":[0,3,99],"-9":[1,0,5]}"""))
        assertEquals(3, stats.getJSONArray("5").getInt(1))
        assertTrue(stats.has("-9"))
        val history = JSONArray(ids.prefsValue("history", "entries", "[[101,1000],[-9,2000]]"))
        assertEquals(6L, history.getJSONArray(0).getLong(0))
        assertEquals(1000L, history.getJSONArray(0).getLong(1))
        // Other prefs pass through untouched.
        assertEquals("""{"100":1}""", ids.prefsValue("settings", "whatever", """{"100":1}"""))
    }

    @Test fun backupsWithoutSongListsChangeNothing() {
        val lib = LibraryContents(favorites = listOf(1, 2))
        assertEquals(lib, IdMatcher.NONE.library(lib))
        assertEquals("1,2,3", IdMatcher.NONE.playLog("1,2,3"))
    }

    // ---- The pre-1.61 library format ----

    @Test fun oldLibraryFormatIsRead() {
        val entries = mapOf(
            "favorites" to "[3,1,-7]",
            "favAlbums" to "[10]",
            "favArtists" to "[\"band\"]",
            "groups" to """[{"id":"g","songs":[1,2],"color":-65536},{"id":"h","songs":[4,5]}]""",
            "playlists" to """[{"id":"p","name":"Mix","songs":[2,1],"groups":[{"id":"x","songs":[2,1]}],"description":"d","favorite":true,"artVersion":5}]""",
        )
        val c = LibraryData.fromLegacy(entries)
        assertEquals(listOf(3L, 1L, -7L), c.favorites)
        assertEquals(setOf(10L), c.favoriteAlbums)
        assertEquals(setOf("band"), c.favoriteArtists)
        assertEquals(listOf(LinkGroup("g", listOf(1, 2), -65536), LinkGroup("h", listOf(4, 5))), c.groups)
        val p = c.playlists.single()
        assertEquals(Playlist("p", "Mix", listOf(2, 1), listOf(LinkGroup("x", listOf(2, 1))), "d", true, 5), p)
        // Missing or broken entries read as empty instead of failing.
        assertEquals(LibraryContents(), LibraryData.fromLegacy(mapOf("favorites" to "not json")))
    }

    @Test fun aSongWithoutAYearStaysInItsAlbum() {
        fun song(id: Long, album: Long, year: Int, track: Int) = Song(id, "Song $id", "The Zebras", "Album $album", 200_000, albumId = album, year = year, track = track)
        val songs = listOf(song(1, 20, 2001, 3), song(2, 20, 0, 2), song(3, 20, 2001, 1), song(4, 19, 1999, 1), song(5, 30, 0, 1))
        assertEquals(listOf(4L, 3, 2, 1, 5), Sorting.sortSongs(songs, SongSort.Artist).map { it.id })
    }
}
