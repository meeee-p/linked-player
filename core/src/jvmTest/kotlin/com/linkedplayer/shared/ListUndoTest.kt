package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class ListUndoTest {
    private data class Item(val id: String, val songs: List<Int>, val name: String = id)

    private fun undo(now: List<Item>, before: List<Item>, after: List<Item>) =
        ListUndo.undo(now, before, after, Item::id) { n, b, a -> n.copy(songs = ListUndo.undo(n.songs, b.songs, a.songs)) }

    @Test fun nothingElseChanged() {
        val before = listOf(1, 2, 3, 4, 5)
        assertEquals(before, ListUndo.undo(listOf(1, 4), before, listOf(1, 4)))
        assertEquals(before, ListUndo.undo(listOf(9, 8, 1, 2, 3, 4, 5), before, listOf(9, 8, 1, 2, 3, 4, 5)))
        assertEquals(before, ListUndo.undo(emptyList(), before, emptyList()))
    }

    @Test fun laterChangesStay() {
        // 2 and 3 were removed; since then 1 went and 7 and 6 came.
        assertEquals(listOf(2, 3, 7, 4, 6), ListUndo.undo(listOf(7, 4, 6), listOf(1, 2, 3, 4), listOf(1, 4)))
        // Already back by itself: not there twice.
        assertEquals(listOf(1, 2, 3), ListUndo.undo(listOf(1, 2, 3), listOf(1, 2, 3), listOf(1, 3)))
        // Added by the change, but taken out again since.
        assertEquals(listOf(1), ListUndo.undo(listOf(1), listOf(1), listOf(1, 2)))
    }

    @Test fun aDeletedPlaylistComesBackWithoutLosingWhatASyncBrought() {
        val a = Item("a", listOf(1, 2)); val b = Item("b", listOf(3)); val c = Item("c", listOf(4))
        val synced = listOf(a.copy(songs = listOf(1, 2, 9)), c, Item("new", listOf(5)))
        assertEquals(listOf(synced[0], b, c, synced[2]), undo(synced, listOf(a, b, c), listOf(a, c)))
    }

    @Test fun aChangedPlaylistGetsOnlyItsSongsBack() {
        val before = listOf(Item("a", listOf(1, 2, 3)))
        val after = listOf(Item("a", listOf(1, 3)))
        assertEquals(listOf(Item("a", listOf(1, 2, 3, 4), "renamed")), undo(listOf(Item("a", listOf(1, 3, 4), "renamed")), before, after))
        // Deleted since: it stays deleted.
        assertEquals(emptyList<Item>(), undo(emptyList(), before, after))
    }

    @Test fun aMovedSongGoesBack() {
        // 2 can't be found and is replaced by 4, which was further down.
        val before = listOf(1, 2, 3, 4); val after = listOf(1, 4, 3)
        assertEquals(before, ListUndo.undo(after, before, after))
        // Also with a song added and one taken out since (2 followed 1, which is gone: it goes first).
        assertEquals(listOf(2, 9, 3, 4), ListUndo.undo(listOf(9, 4, 3), before, after))
        // Put in another order since: that order stays.
        assertEquals(listOf(3, 4, 1, 2), ListUndo.undo(listOf(3, 4, 1), before, after))
    }

    @Test fun aSwappedSong() = assertEquals(listOf(1, 2, 3), ListUndo.undo(listOf(1, 9, 3), listOf(1, 2, 3), listOf(1, 9, 3)))
}
