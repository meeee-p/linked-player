package com.linkedplayer.app

/**
 * Linked groups play from the top: when you start a song in the middle of a linked group, the
 * group's earlier songs (those in the same list) play first, in order.
 */
object LinkedStart {
    /** Library-wide links, kept current by [AppViewModel]. */
    @Volatile var libraryGroups: List<List<Long>> = emptyList()

    /**
     * Returns the list to play and where to start. If the earlier songs of [start]'s group sit
     * right before it, playing just starts earlier; otherwise they're moved in front of it.
     */
    fun arrange(ids: List<Long>, start: Int, groups: List<List<Long>>): Pair<List<Long>, Int> {
        val id = ids.getOrNull(start) ?: return ids to start
        val group = groups.firstOrNull { id in it } ?: return ids to start
        val before = group.subList(0, group.indexOf(id).coerceAtLeast(0)).filter { it in ids }
        if (before.isEmpty()) return ids to start
        if (start >= before.size && ids.subList(start - before.size, start) == before) return ids to start - before.size
        val out = ids.toMutableList()
        var at = start
        for (b in before) {
            val i = out.indexOf(b)
            if (i >= 0) {
                out.removeAt(i)
                if (i < at) at--
            }
        }
        out.addAll(at, before)
        return out to at
    }
}
