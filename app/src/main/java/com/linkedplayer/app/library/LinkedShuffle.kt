package com.linkedplayer.app.library

import com.linkedplayer.app.stats.PlayStat
import com.linkedplayer.shared.linkedShuffle
import kotlin.random.Random

/**
 * Shuffles songs keeping each linked group together, back to back in its saved order (see
 * [linkedShuffle] in :core). Earlier groups win when a song is in two, so pass a playlist's own
 * links before library-wide ones.
 */
object LinkedShuffle {
    fun shuffle(songs: List<Song>, groups: List<LinkGroup>, smart: Boolean, plays: Map<Long, PlayStat> = emptyMap(), random: Random = Random.Default): List<Song> =
        linkedShuffle(songs, groups.map { it.songIds }, { it.id }, { it.libraryArtist }, smart, random) { (plays[it.id] ?: plays[Dedup.canonical(it.id)])?.lastPlayed ?: 0L }
}
