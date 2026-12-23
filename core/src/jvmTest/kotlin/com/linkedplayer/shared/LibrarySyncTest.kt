package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncTest {
    private val empty = SyncData()

    @Test fun firstSyncCombinesBothSides() {
        val local = SyncData(favorites = listOf("a", "b"), favoriteArtists = listOf("x"))
        val remote = SyncData(favorites = listOf("c", "a"), favoriteArtists = listOf("y"))
        val out = SyncMerge.merge(empty, local, remote)
        assertEquals(listOf("c", "a", "b"), out.favorites)
        assertEquals(listOf("x", "y"), out.favoriteArtists)
    }

    @Test fun removalOnThisDeviceWins() {
        val base = SyncData(favorites = listOf("a", "b"))
        val local = SyncData(favorites = listOf("b"))   // unfavorited "a" here
        val remote = SyncData(favorites = listOf("a", "b"))
        assertEquals(listOf("b"), SyncMerge.merge(base, local, remote).favorites)
    }

    @Test fun removalOnOtherDeviceWins() {
        val base = SyncData(favorites = listOf("a", "b"), favoriteAlbums = listOf("al"))
        val local = SyncData(favorites = listOf("a", "b"), favoriteAlbums = listOf("al"))
        val remote = SyncData(favorites = listOf("a"), favoriteAlbums = emptyList())
        val out = SyncMerge.merge(base, local, remote)
        assertEquals(listOf("a"), out.favorites)
        assertEquals(emptyList<String>(), out.favoriteAlbums)
    }

    @Test fun nothingChangedStaysTheSame() {
        val data = SyncData(
            favorites = listOf("a"), favoriteAlbums = listOf("al"), groups = listOf(SyncGroup("g", listOf("a", "b"))),
            playlists = listOf(SyncPlaylist("p", "Mix", songs = listOf("a", "b"))),
            plays = listOf(SyncPlay("a", 10)), history = listOf(SyncHistoryEntry("a", 1000)),
        )
        assertEquals(data, SyncMerge.merge(data, data, data))
    }

    /** The library was changed during a sync, so its result couldn't be put in. */
    @Test fun changesMadeDuringASyncLoseNothing() {
        val old = SyncPlaylist("p", "Mix", songs = listOf("a", "b"))
        val base = SyncData(favorites = listOf("a"), playlists = listOf(old))
        val before = SyncData(favorites = listOf("mine", "a"), playlists = listOf(old))
        // Another device added a favorite, a song in the playlist and a new playlist.
        val other = SyncPlaylist("q", "Theirs", songs = listOf("x", "y"))
        val server = SyncData(favorites = listOf("theirs", "a"), playlists = listOf(old.copy(songs = listOf("a", "b", "new")), other))
        val result = SyncMerge.merge(base, before, server)
        // Meanwhile here: "mine" is unfavorited again and "c" goes into the playlist.
        val now = SyncData(favorites = listOf("a"), playlists = listOf(old.copy(songs = listOf("a", "b", "c"))))

        val next = SyncMerge.merge(SyncMerge.baseUntilApplied(base, before, result), now, result)
        assertEquals(listOf("theirs", "a"), next.favorites)
        assertEquals(listOf("a", "b", "c", "new"), next.playlists.first { it.id == "p" }.songs)
        assertEquals(other, next.playlists.first { it.id == "q" })
        // What went wrong before: with the result as "last synced", their songs look removed here.
        assertEquals(listOf("a"), SyncMerge.merge(result, now, result).favorites)
    }

    @Test fun pathsAreKeptUntilTheResultIsIn() {
        val base = SyncData(paths = mapOf("1" to "a.flac"))
        val result = SyncData(favorites = listOf("9"), paths = mapOf("9" to "a.flac"))
        val kept = SyncMerge.baseUntilApplied(base, SyncData(favorites = listOf("1")), result)
        assertEquals(mapOf("1" to "a.flac", "9" to "a.flac"), kept.paths)
        // The song has a new server id: still one song next time.
        val next = SyncMerge.mergeKeepingPaths(kept, SyncData(favorites = listOf("1")), result, mapOf("9" to "a.flac"))
        assertEquals(listOf("9"), next.favorites)
    }

    @Test fun playlistDeletedHereStaysDeleted() {
        val p = SyncPlaylist("p", "Mix", songs = listOf("a"))
        val base = SyncData(playlists = listOf(p))
        val out = SyncMerge.merge(base, SyncData(), base)
        assertTrue(out.playlists.isEmpty())
    }

    @Test fun playlistDeletedHereButEditedElsewhereIsKept() {
        val p = SyncPlaylist("p", "Mix", songs = listOf("a"))
        val edited = p.copy(songs = listOf("a", "b"))
        val out = SyncMerge.merge(SyncData(playlists = listOf(p)), SyncData(), SyncData(playlists = listOf(edited)))
        assertEquals(listOf(edited), out.playlists)
    }

    @Test fun playlistEditedOnBothSidesCombinesChanges() {
        val base = SyncPlaylist("p", "Mix", songs = listOf("a", "b", "c"))
        val local = base.copy(name = "Road trip", songs = listOf("c", "a", "b"))       // renamed + reordered here
        val remote = base.copy(favorite = true, songs = listOf("a", "b", "c", "d"))   // starred + song added there
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(local)), SyncData(playlists = listOf(remote))).playlists.single()
        assertEquals("Road trip", out.name)
        assertTrue(out.favorite)
        assertEquals(listOf("c", "a", "b", "d"), out.songs)
    }

    @Test fun songRemovedFromPlaylistElsewhereGoes() {
        val base = SyncPlaylist("p", "Mix", songs = listOf("a", "b", "c"))
        val local = base.copy(name = "New name")
        val remote = base.copy(songs = listOf("a", "c"))
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(local)), SyncData(playlists = listOf(remote))).playlists.single()
        assertEquals(listOf("a", "c"), out.songs)
        assertEquals("New name", out.name)
    }

    @Test fun aSongStaysInOneGroup() {
        val local = SyncData(groups = listOf(SyncGroup("g1", listOf("a", "b"))))
        val remote = SyncData(groups = listOf(SyncGroup("g2", listOf("b", "c"))))
        val out = SyncMerge.merge(empty, local, remote)
        // g1 keeps "b"; g2 is left with just "c", so it goes.
        assertEquals(listOf(SyncGroup("g1", listOf("a", "b"))), out.groups)
    }

    @Test fun groupNameAndSongsChangedOnDifferentDevicesBothStay() {
        val base = SyncData(groups = listOf(SyncGroup("g", listOf("a", "b"))))
        val local = SyncData(groups = listOf(SyncGroup("g", listOf("a", "b", "c"))))
        val remote = SyncData(groups = listOf(SyncGroup("g", listOf("a", "b"), name = "Suite")))
        assertEquals(SyncGroup("g", listOf("a", "b", "c"), name = "Suite"), SyncMerge.merge(base, local, remote).groups.single())
        // And the name survives the JSON round trip; an unnamed group writes no name at all.
        val json = SyncJson.encodeData(remote)
        assertEquals("Suite", SyncJson.decodeData(json).groups.single().name)
        assertFalse(SyncJson.encodeData(base).contains("name"))
    }

    @Test fun playsFromBothDevicesAddUp() {
        val local = SyncData(plays = listOf(SyncPlay("a", 100), SyncPlay("b", 300)))
        val remote = SyncData(plays = listOf(SyncPlay("a", 100), SyncPlay("c", 200)))
        assertEquals(listOf(100L, 200L, 300L), SyncMerge.merge(empty, local, remote).plays.map { it.start })
    }

    @Test fun clearedHistoryStaysCleared() {
        val old = SyncHistoryEntry("a", 1_000)
        val newer = SyncHistoryEntry("b", 5_000)
        val local = SyncData(history = emptyList(), historyClearedAt = 2_000)
        val remote = SyncData(history = listOf(old, newer))
        val out = SyncMerge.merge(SyncData(history = listOf(old)), local, remote)
        assertEquals(listOf(newer), out.history)
        assertEquals(2_000L, out.historyClearedAt)
    }

    @Test fun historyKeepsTheLast500() {
        val many = (1..600L).map { SyncHistoryEntry("s$it", it) }
        val out = SyncMerge.merge(empty, SyncData(history = many), empty)
        assertEquals(500, out.history.size)
        assertEquals(101L, out.history.first().at)
    }

    @Test fun aPlaylistIsNeverMostlyWipedOutBySync() {
        val all = (1..400).map { "s$it" }
        val base = SyncPlaylist("p", "Big", songs = all)
        // The other device sent a version missing 317 songs (it couldn't see them).
        val remote = base.copy(songs = all.take(83))
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(base)), SyncData(playlists = listOf(remote)))
        assertEquals(400, out.playlists.single().songs.size)
        // This device lost sight of them: the same.
        val out2 = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(remote)), SyncData(playlists = listOf(base)))
        assertEquals(400, out2.playlists.single().songs.size)
    }

    @Test fun removingAFewSongsStillWorks() {
        val all = (1..400).map { "s$it" }
        val base = SyncPlaylist("p", "Big", songs = all)
        val remote = base.copy(songs = all.drop(10))
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(base)), SyncData(playlists = listOf(remote)))
        assertEquals(390, out.playlists.single().songs.size)
    }

    @Test fun manySongsRemovedByHandStayRemoved() {
        val all = (1..80).map { "s$it" }
        val base = SyncPlaylist("p", "Road", songs = all)
        val gone = all.take(30)
        val removals = gone.map { SyncRemoval("p", it, 1_000L) }
        val mine = SyncData(playlists = listOf(base.copy(songs = all.drop(30))), removed = removals)
        val server = SyncData(playlists = listOf(base))
        // This device removed 30 of 80 by hand: it sticks here...
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), mine, server)
        assertEquals(50, out.playlists.single().songs.size)
        assertEquals(30, out.removed.size)
        // ...and on the other device, which still has all 80 as its base.
        val there = SyncMerge.merge(SyncData(playlists = listOf(base)), server, out)
        assertEquals(50, there.playlists.single().songs.size)
    }

    @Test fun removalsByHandOnlyExplainTheirOwnSongs() {
        val all = (1..80).map { "s$it" }
        val base = SyncPlaylist("p", "Road", songs = all)
        // 10 removed by hand, 30 more vanished (a device that can't see them): the 30 come back.
        val local = base.copy(songs = all.drop(40))
        val removals = all.take(10).map { SyncRemoval("p", it, 5L) }
        val out = SyncMerge.merge(SyncData(playlists = listOf(base)), SyncData(playlists = listOf(local), removed = removals), SyncData(playlists = listOf(base)))
        assertEquals(70, out.playlists.single().songs.size)
        assertTrue(out.playlists.single().songs.none { it in all.take(10) })
    }

    @Test fun favoritesRemovedByHandStayRemoved() {
        val all = (1..40).map { "f$it" }
        val local = SyncData(favorites = all.drop(25), removed = all.take(25).map { SyncRemoval(SyncData.FAVORITES_LIST, it, 9L) })
        val out = SyncMerge.merge(SyncData(favorites = all), local, SyncData(favorites = all))
        assertEquals(15, out.favorites.size)
    }

    @Test fun oldOrUndoneRemovalsAreDropped() {
        val day = 24L * 3600 * 1000
        val removals = listOf(
            SyncRemoval("p", "a", 0L),          // 40 days older than the newest: dropped
            SyncRemoval("p", "b", 40 * day),
            SyncRemoval("p", "c", 40 * day),    // added back: dropped
            SyncRemoval("gone", "d", 40 * day), // its playlist was deleted: dropped
        )
        val pl = SyncPlaylist("p", "Mix", songs = listOf("c", "x"))
        val out = SyncMerge.merge(SyncData(), SyncData(playlists = listOf(pl), removed = removals), SyncData())
        assertEquals(listOf(SyncRemoval("p", "b", 40 * day)), out.removed)
        // A newer removal of the same song wins; renames follow songs.
        val again = SyncMerge.merge(SyncData(), SyncData(playlists = listOf(pl), removed = listOf(SyncRemoval("p", "b", 41 * day))), out)
        assertEquals(listOf(SyncRemoval("p", "b", 41 * day)), again.removed)
        assertEquals("B", out.renamedSongs(mapOf("b" to "B")).removed.single().song)
    }

    @Test fun jsonRoundTrip() {
        val env = SyncEnvelope(rev = 3, writer = "w", data = SyncData(
            favorites = listOf("a"), groups = listOf(SyncGroup("g", listOf("a", "b"), color = -65536)),
            playlists = listOf(SyncPlaylist("p", "Mix", "desc", true, listOf("a"), art = "AAAA")),
            plays = listOf(SyncPlay("a", 5, 200)), history = listOf(SyncHistoryEntry("a", 9)), historyClearedAt = 1,
        ))
        assertEquals(env, SyncJson.decode(SyncJson.encode(env)))
        // Unknown fields from a newer version are ignored.
        assertEquals(SyncData(favorites = listOf("a")), SyncJson.decodeData("""{"favorites":["a"],"somethingNew":1}"""))
    }
}

class ShuffleIdsTest {
    @Test fun groupsStayTogetherInOrder() {
        val ids = (1..20).map { "s$it" }
        val out = linkedShuffleIds(ids, ids.map { "Artist" }, listOf(listOf("s3", "s1", "s2")), smart = false, lastPlayedSec = emptyList())
        assertEquals(ids.toSet(), out.toSet())
        val at = out.indexOf("s3")
        assertEquals(listOf("s3", "s1", "s2"), out.subList(at, at + 3))
    }
}

class HistoryShareTest {
    @Test fun partsAndNames() {
        val items = (1..60_000L).map { HistoryItem(it, "A", "S$it") }
        val parts = HistoryShare.parts("me", items)
        assertEquals(listOf(25_000, 25_000, 10_000), parts.map { it.items.size })
        assertEquals(1L, parts[0].items.first().time)
        assertEquals(3, HistoryShare.partOf(HistoryShare.nameFor(3)))
        assertEquals(null, HistoryShare.partOf("Something else"))
    }

    @Test fun roundTripAndMerge() {
        val part = HistoryPart("me", 1, listOf(HistoryItem(5, "A", "B", "C"), HistoryItem(6, "D", "E")))
        assertEquals(part, HistoryShare.decode(HistoryShare.encode(part)))
        val merged = HistoryShare.merge(listOf(HistoryItem(3, "x", "y"), HistoryItem(5, "A", "B")), part.items)
        assertEquals(listOf(3L, 5L, 6L), merged.map { it.time })
    }

    @Test fun songsWithNewServerIdsAreFoundByPath() {
        // The server was rescanned: song "1" is now "9" (same file), "2" is gone, "3" didn't change.
        val paths = mapOf("1" to "Lossless/A/2001 - X/01 - One.flac", "2" to "Lossless/A/2001 - X/02 - Two.flac", "3" to "Lossless/B/1999 - Y/01 - Three.flac")
        val current = mapOf("9" to "lossless\\A\\2001 - X\\01 - One.flac", "3" to paths.getValue("3"))
        assertEquals(mapOf("1" to "9"), PathMatch.renames(paths, current))
        val playlist = SyncPlaylist("p", "Mix", songs = listOf("1", "2", "3"), groups = listOf(SyncGroup("g", listOf("1", "3"))))
        val base = SyncData(favorites = listOf("1"), playlists = listOf(playlist), paths = paths)
        // This device still has the old ids; the server copy too.
        val merged = SyncMerge.mergeKeepingPaths(base, base.copy(paths = emptyMap()), base, current)
        assertEquals(listOf("9"), merged.favorites)
        assertEquals(listOf("9", "2", "3"), merged.playlists.single().songs)
        assertEquals(listOf("9", "3"), merged.playlists.single().groups.single().songs)
        assertEquals(current.getValue("9"), merged.paths["9"])
        assertEquals(paths.getValue("2"), merged.paths["2"]) // kept, so it can still be found later
        // Two songs claiming the same path: no guessing.
        assertEquals(emptyMap<String, String>(), PathMatch.renames(mapOf("1" to "a/b.flac"), mapOf("8" to "a/b.flac", "9" to "A/B.flac")))
    }
}
