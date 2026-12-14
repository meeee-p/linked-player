package com.linkedplayer.shared

/**
 * Linked groups play from the top (every app): when you start a song in the middle of a linked
 * group, the group's earlier songs (those in the same list) play first, in order. The iPhone's
 * `LinkedStart` (Core/LinkedMoves.swift) is the same.
 */
object LinkedStart {
    /**
     * Returns the list to play and where to start. If the earlier songs of [start]'s group sit
     * right before it, playing just starts earlier; otherwise they're moved in front of it.
     * [group] gives a song's linked group (its songs in order), or null.
     */
    fun <T> arrange(ids: List<T>, start: Int, group: (T) -> List<T>?): Pair<List<T>, Int> {
        val id = ids.getOrNull(start) ?: return ids to start
        val g = group(id) ?: return ids to start
        val before = g.subList(0, g.indexOf(id).coerceAtLeast(0)).filter { it in ids }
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

    /**
     * Play next / Add to queue: each song in [ids] brings its whole linked group, in the group's
     * order, where the song was; a song already brought in by an earlier one isn't added twice.
     * [group] gives a song's linked group (its songs in order), or null.
     */
    fun <T> withGroups(ids: List<T>, group: (T) -> List<T>?): List<T> {
        val out = LinkedHashSet<T>()
        for (id in ids) {
            val g = group(id)
            if (g == null || id !in g) out.add(id) else out.addAll(g)
        }
        return out.toList()
    }

    /** The same, with the groups given as lists (the first group holding a song wins). */
    fun <T> withGroups(ids: List<T>, groups: List<List<T>>): List<T> =
        withGroups(ids) { id -> groups.firstOrNull { id in it } }

    /**
     * The "End of linked group" sleep timer: stop after [current] when it's the group's last song
     * in the queue, that is when [next] (null at the end of the queue) isn't in [group] too. A
     * song outside the group (you skipped away from it) stops at its own end.
     */
    fun <T> stopsAfter(current: T, next: T?, group: List<T>): Boolean =
        current !in group || next == null || next !in group || next == current

    /** The same, with the groups given as lists (the first group holding a song wins). */
    fun <T> arrange(ids: List<T>, start: Int, groups: List<List<T>>): Pair<List<T>, Int> =
        arrange(ids, start) { id -> groups.firstOrNull { id in it } }
}
