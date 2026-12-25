package com.linkedplayer.shared

/**
 * Linking songs from Up Next (every app): the songs picked, in the order picked, become a linked
 * group, and the queue gathers them: each picked song moves right after the one picked before it,
 * so the group plays together from where the first one was.
 */
object QueueLink {
    /** The moves (from a position, to a position), one after the other, that gather [picked] (positions, in pick order) in a queue of [size]. */
    fun moves(size: Int, picked: List<Int>): List<Pair<Int, Int>> {
        val order = (0 until size).toMutableList()
        return picked.distinct().filter { it in 0 until size }.zipWithNext().mapNotNull { (before, song) ->
            val after = order.indexOf(before)
            val from = order.indexOf(song)
            val to = if (from > after) after + 1 else after
            if (from == to) null else (from to to).also { order.add(to, order.removeAt(from)) }
        }
    }

    /** [items] with those [moves] done. */
    fun <T> gather(items: List<T>, picked: List<Int>): List<T> =
        items.toMutableList().apply { moves(size, picked).forEach { (from, to) -> add(to, removeAt(from)) } }
}
