package com.linkedplayer.shared

/**
 * Up Next in two parts (every app). The Queue: songs added by hand (Play Next, Add to Queue), each played once.
 * Continue Playing: what you started, a playlist or album, in its order or shuffled.
 *
 * Both are one list in the player, with a mark on the songs added by hand ("by hand", true). After the playing song
 * come first the rest of its linked group ("lead"), so linked songs stay together, then the Queue, then the rest of
 * Continue Playing. Shuffling and starting something else leave the Queue alone.
 */
object HandQueue {
    /** After the playing song: [lead] songs of Continue Playing come before the Queue, which has [queued]. */
    data class Parts(val lead: Int, val queued: Int)

    /** The songs [from] until [until] move together, so that the first ends up at [to] (counted without them). */
    data class Move(val from: Int, val until: Int, val to: Int)

    /** Where a dragged song lands: its place among the songs after the playing one, and whether that's in the Queue. */
    data class Landing(val to: Int, val byHand: Boolean)

    fun parts(byHand: List<Boolean>, index: Int): Parts {
        val start = (index + 1 until byHand.size).firstOrNull { byHand[it] } ?: return Parts(0, 0)
        return Parts(start - index - 1, byHand.subList(start, byHand.size).takeWhile { it }.size)
    }

    /** How many songs right after the one at [index] go on with its linked [group], in the group's order. */
    fun <T> linkedRest(ids: List<T>, index: Int, group: List<T>): Int {
        var at = ids.getOrNull(index)?.let(group::indexOf) ?: return 0
        if (at < 0) return 0
        return ids.drop(index + 1).takeWhile { id -> group.indexOf(id).let { next -> (next > at).also { if (it) at = next } } }.size
    }

    /** Where songs go in: [next] at the start of the Queue, else at its end. [group]: the playing song's. */
    fun <T> place(ids: List<T>, byHand: List<Boolean>, index: Int, group: List<T>, next: Boolean): Int {
        if (ids.isEmpty()) return 0
        val afterGroup = index + 1 + linkedRest(ids, index, group)
        val parts = parts(byHand, index)
        if (parts.queued == 0) return afterGroup
        val start = index + 1 + parts.lead
        return maxOf(afterGroup, if (next) start else start + parts.queued)
    }

    /**
     * Another song plays: it was [from], now it's [to]. What to move, one after the other, so that the Queue comes next again:
     * it isn't skipped by jumping to a song after it, and going back doesn't put songs before it.
     * [group]: the linked group of the song at [to].
     */
    fun <T> moves(ids: List<T>, byHand: List<Boolean>, from: Int, to: Int, group: List<T>): List<Move> {
        if (from !in ids.indices || to !in ids.indices || from == to) return emptyList()
        val rest = linkedRest(ids, to, group)
        if (to > from) {
            val (lead, queued) = parts(byHand, from)
            val start = from + 1 + lead
            if (queued == 0 || to < start + queued) return emptyList()
            return listOf(Move(start, start + queued, to - queued + 1 + rest))
        }
        val out = mutableListOf<Move>()
        val first = (to + 1 until ids.size).firstOrNull { byHand[it] } ?: return out
        var at = minOf(to + 1 + rest, first)
        var i = first
        while (i < ids.size) {
            if (!byHand[i]) { i++; continue }
            val until = (i until ids.size).firstOrNull { !byHand[it] } ?: ids.size
            if (i != at) out += Move(i, until, at)
            at += until - i
            i = until
        }
        return out
    }

    /** [items] with [moves] done. */
    fun <T> moved(items: List<T>, moves: List<Move>): List<T> = items.toMutableList().apply {
        for (m in moves) {
            val block = subList(m.from, m.until).toList()
            subList(m.from, m.until).clear()
            addAll(m.to, block)
        }
    }

    /**
     * Dragging in Up Next. Its rows are the songs after the playing one, and while there's a Queue two titles: "Queue" before
     * its first song, "Continue Playing" after its last. The song at [song] is dropped as row [row] (counted without it).
     */
    fun landing(parts: Parts, song: Int, row: Int): Landing {
        val (lead, queued) = parts
        if (queued == 0) return Landing(row, false)
        val before = if (song < lead) lead - 1 else lead
        val inQueue = if (song in lead until lead + queued) queued - 1 else queued
        // Nothing goes above "Queue", unless linked songs are there already.
        val at = if (lead == 0) maxOf(row, 1) else row
        return when {
            at <= before -> Landing(at, false)
            at <= before + 1 + inQueue -> Landing(at - 1, true)
            else -> Landing(at - 2, false)
        }
    }

    /** The row of the song at [song], titles counted ([landing]). */
    fun row(parts: Parts, song: Int): Int =
        if (parts.queued == 0 || song < parts.lead) song else if (song < parts.lead + parts.queued) song + 1 else song + 2
}
