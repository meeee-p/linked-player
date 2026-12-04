package com.linkedplayer.app

/**
 * Linked groups play from the top: when you start a song in the middle of a linked group, the
 * group's earlier songs (those in the same list) play first, in order.
 */
object LinkedStart {
    /** Library-wide links, kept current by [AppViewModel]. */
    @Volatile var libraryGroups: List<List<Long>> = emptyList()

    /** See [com.linkedplayer.shared.LinkedStart.arrange] (in :core, shared with the watch and Windows). */
    fun arrange(ids: List<Long>, start: Int, groups: List<List<Long>>): Pair<List<Long>, Int> =
        com.linkedplayer.shared.LinkedStart.arrange(ids, start, groups)
}
