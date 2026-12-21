package com.linkedplayer.app

import com.linkedplayer.shared.linkedShuffle
import kotlin.random.Random

/**
 * Shuffles songs keeping each linked group together, back to back in its saved order (see
 * [linkedShuffle] in the shared module, which the watch uses too). Earlier groups win when a
 * song is in two, so pass a playlist's own links before library-wide ones.
 */
object LinkedShuffle {
    fun shuffle(
        songs: List<Song>,
        groups: List<LinkGroup>,
        random: Random = Random.Default,
        spreadArtists: Boolean = false,
        lastPlayedSec: ((Song) -> Long)? = null,
    ): List<Song> = linkedShuffle(
        songs, groups.map { it.songIds }, { it.id }, { it.libraryArtist }, spreadArtists, random,
        lastPlayedSec = lastPlayedSec, nowSec = System.currentTimeMillis() / 1000,
    )
}
