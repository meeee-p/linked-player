package com.linkedplayer.app.wear

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** The watch's copy of the linked shuffle keeps groups together and in order, like the phone's. */
class WatchShuffleTest {
    private fun song(id: Long) = WSong(id, "Song $id", "Artist ${id % 3}", "Album", "", id / 4, 200_000, id.toInt(), "mp3")

    @Test fun keepsLinkedGroupsTogetherAndInOrder() {
        val songs = (1L..20L).map(::song)
        val groups = listOf(listOf(4L, 5L, 6L), listOf(15L, 2L))
        for (smart in listOf(false, true)) repeat(200) { seed ->
            val ids = WatchShuffle.shuffle(songs, groups, smart, Random(seed)).map { it.id }
            assertEquals(songs.map { it.id }.sorted(), ids.sorted())
            for (g in groups) {
                val start = ids.indexOf(g.first())
                assertEquals(g, ids.subList(start, start + g.size))
            }
        }
    }
}
