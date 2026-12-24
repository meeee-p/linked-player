package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The app's pure logic, run on every CI build (no device needed): if a change breaks linked
 * groups, file names or stats, the build fails before it reaches the phone.
 */
class CoreLogicTest {
    private fun song(id: Long, artist: String = "Artist ${id % 4}", album: Long = id / 3, durationMs: Long = 200_000) =
        Song(id = id, title = "Song $id", artist = artist, album = "Album $album", durationMs = durationMs, albumId = album)

    private val songs = (1L..30L).map { song(it) }
    private val groups = listOf(
        LinkGroup("a", listOf(5, 6, 7)),
        LinkGroup("b", listOf(20, 3)), // order matters: 20 then 3
        LinkGroup("c", listOf(99, 12)), // 99 isn't in the list: 12 still plays
    )

    private fun assertGroupsIntact(result: List<Song>) {
        val ids = result.map { it.id }
        assertEquals("every song exactly once", songs.map { it.id }.sorted(), ids.sorted())
        for (g in groups) {
            val present = g.songIds.filter { id -> songs.any { it.id == id } }
            val start = ids.indexOf(present.first())
            assertEquals("group ${g.id} together and in order", present, ids.subList(start, start + present.size))
        }
    }

    @Test fun shuffleKeepsLinkedGroupsTogetherAndInOrder() {
        repeat(200) { seed -> assertGroupsIntact(LinkedShuffle.shuffle(songs, groups, Random(seed))) }
    }

    @Test fun smartShuffleKeepsLinkedGroupsTogetherAndInOrder() {
        repeat(200) { seed -> assertGroupsIntact(LinkedShuffle.shuffle(songs, groups, Random(seed), spreadArtists = true)) }
    }

    @Test fun smartShuffleSpreadsArtists() {
        // 4 artists, no links: the same artist should rarely be back to back.
        val plain = songs.filter { it.id !in setOf(3L, 5L, 6L, 7L, 12L, 20L) }
        var repeats = 0
        repeat(50) { seed ->
            val r = LinkedShuffle.shuffle(plain, emptyList(), Random(seed), spreadArtists = true)
            repeats += r.zipWithNext().count { (a, b) -> a.artist == b.artist }
        }
        assertTrue("same artist back to back $repeats times in 50 shuffles", repeats < 50 * 3)
    }

    @Test fun movingInAPlaylistKeepsBlocksWhole() {
        val g = mapOf(2L to "a", 3L to "a", 4L to "a", 6L to "b", 7L to "b")
        val f = { id: Long -> g[id] }
        val ids = listOf(1L, 2, 3, 4, 5, 6, 7, 8)
        assertEquals(listOf(2L, 3, 4, 1, 5, 6, 7, 8), LinkedMove.move(ids, 1, 4, f))
        assertEquals(listOf(1L, 5, 2, 3, 4, 6, 7, 8), LinkedMove.move(ids, 3, 5, f))
        assertEquals(listOf(1L, 5, 6, 7, 2, 3, 4, 8), LinkedMove.move(ids, 2, 7, f))
        assertEquals(ids, LinkedMove.move(ids, 2, 4, f))
        assertEquals(setOf(4L, 5, 7, 8), LinkedMove.dropTargets(ids, 1, f))
        assertEquals(setOf(2L, 3, 4), LinkedMove.companions(ids, 3, f))
        assertEquals(listOf(0..0, 1..3, 4..4, 5..6, 7..7), LinkedMove.blocks(ids, f))
        // Dragging a whole block onto the first song of the next block moves it past that block.
        assertEquals(listOf(1L, 5, 2, 3, 4, 6, 7, 8), LinkedMove.move(ids, 2, 5, f))
        assertEquals(listOf(1L, 6, 7, 2, 3, 4, 5, 8), LinkedMove.move(ids, 6, 2, f))
    }

    @Test fun linkedGroupsStartFromTheTop() {
        val g = listOf(listOf(2L, 3L, 4L))
        // Right before it already: start earlier.
        assertEquals(listOf(1L, 2, 3, 4, 5) to 1, LinkedStart.arrange(listOf(1L, 2, 3, 4, 5), 3, g))
        // Scattered (a list sorted by title): the earlier songs move in front of the tapped one.
        assertEquals(listOf(1L, 2, 3, 4, 5) to 1, LinkedStart.arrange(listOf(3L, 1, 4, 5, 2), 2, g))
        assertEquals(listOf(2L, 3, 5, 1) to 0, LinkedStart.arrange(listOf(3L, 5, 1, 2), 0, g))
        // First song, an unlinked song, or earlier songs not in the list: unchanged.
        assertEquals(listOf(1L, 2, 3) to 1, LinkedStart.arrange(listOf(1L, 2, 3), 1, g))
        assertEquals(listOf(1L, 5) to 1, LinkedStart.arrange(listOf(1L, 5), 1, g))
        assertEquals(listOf(4L, 9) to 0, LinkedStart.arrange(listOf(4L, 9), 0, g))
    }

    @Test fun hexColorsReadAndWrite() {
        assertEquals(0xFFFF9500.toInt(), HexColor.parse("#FF9500"))
        assertEquals(0xFFFF9500.toInt(), HexColor.parse(" ff9500 "))
        assertEquals(0xFFFF9900.toInt(), HexColor.parse("#f90"))
        assertEquals(0xFF123456.toInt(), HexColor.parse("80123456"))
        assertEquals(null, HexColor.parse("#GG0000"))
        assertEquals(null, HexColor.parse("#12345"))
        assertEquals("#FF9500", HexColor.format(0xFFFF9500.toInt()))
    }

    @Test fun downloadNamesFollowTheTemplate() {
        val s = DownloadNames.sample
        assertEquals("Radiohead/OK Computer/03 Subterranean Homesick Alien", DownloadNames.build(s, "{albumartist}/{album}/[{disc}-]{track} {title}", multiDisc = false))
        assertEquals("Radiohead/OK Computer/1-03 Subterranean Homesick Alien", DownloadNames.build(s, "{albumartist}/{album}/[{disc}-]{track} {title}", multiDisc = true))
        assertEquals("AC_DC", DownloadNames.safe("AC/DC"))
    }

    @Test fun smoothVolumeRoundTrips() {
        val max = 15
        var level = 0.05f
        while (level <= 1f) {
            val (step, trim) = FineVolume.split(level, max)
            FineVolume.set(trim)
            assertEquals("level $level", level, FineVolume.level(step, max), 0.02f)
            level += 0.05f
        }
        FineVolume.set(1f)
    }

    @Test fun playlistLengthAndCounts() {
        assertEquals("1 song", songCount(1))
        assertEquals("3 songs", songCount(3))
        assertEquals("3 songs, 10 minutes", playlistLengthText(listOf(song(1), song(2), song(3))))
        assertEquals("1 song, 1 hour 5 minutes", playlistLengthText(listOf(song(1, durationMs = 65 * 60_000L))))
    }

    @Test fun listeningStatsCountThePeriod() {
        val byId = songs.associateBy { it.id }
        val log = listOf(
            PlayLog.Entry(1, 100, 200), PlayLog.Entry(1, 200, 200), PlayLog.Entry(2, 300, 200),
            PlayLog.Entry(5, 50, 200), // before the period
            PlayLog.Entry(999, 400, 100), // not in the library: counted in time, not in tops
        )
        val r = ListeningStats.compute(log, fromSec = 100, songs = byId)
        assertEquals(4, r.plays)
        assertEquals(700L, r.seconds)
        assertEquals(1L to 2, r.topSongs.first())
        assertEquals(2, r.artistCount)
    }

    @Test fun importedEqReadsSignedGains() {
        val eq = PeqImport.parseText("Preamp: +1.5 dB\nFilter 1: ON PK Fc 100 Hz Gain +3.0 dB Q 1\nFilter 2: ON PK Fc 200 Hz Gain -2.5 dB Q 1", "Test")
        assertEquals(1.5, eq.preamp, 0.0)
        assertEquals(listOf(3.0, -2.5), eq.filters.map { it.gain })
    }
}
