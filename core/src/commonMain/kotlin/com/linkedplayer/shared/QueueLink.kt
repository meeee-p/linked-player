package com.linkedplayer.shared

/**
 * Linking songs from Up Next (every app): the songs picked, in the order picked, become a linked
 * group, and the queue gathers them: each picked song moves right after the one picked before it,
 * so the group plays together from where the first one was.
 */
object QueueLink {
    /** The new order of [order] (positions 0 until size) with [picked] (positions, in pick order) gathered. */
    fun gather(size: Int, picked: List<Int>): List<Int> {
        val order = (0 until size).toMutableList()
        val keep = picked.distinct().filter { it in 0 until size }
        for (k in 1 until keep.size) {
            val prev = order.indexOf(keep[k - 1])
            val from = order.indexOf(keep[k])
            val to = if (from > prev) prev + 1 else prev
            if (from != to) order.add(to, order.removeAt(from))
        }
        return order
    }

    /** [items] reordered by [gather]. */
    fun <T> gatherItems(items: List<T>, picked: List<Int>): List<T> = gather(items.size, picked).map { items[it] }
}
