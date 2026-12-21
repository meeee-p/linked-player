package com.linkedplayer.shared

/**
 * Now Playing's second bar while a linked group plays (every app): how far through the whole
 * group you are, and where a drag on that bar lands. Lengths are in milliseconds, one per song of
 * the group in order; an unknown length (0 or less) takes no room.
 */
object GroupProgress {
    /** A place in the group: the song's position in the group and how far into it, in ms. */
    data class Spot(val index: Int, val positionMs: Long)

    /**
     * The group's songs playing together around [current] in [queue]: the longest stretch of
     * neighbouring queue entries holding [current] that are songs of [group] in the group's order
     * (all of it, or only some of its songs, e.g. 2 and 3, or 1 and 3). The bar covers just these;
     * since the queue keeps the songs already played, skipping ahead and going back doesn't change
     * it. A song repeated, or the group queued twice in a row, starts a new stretch. Null when fewer
     * than two songs of the group are together.
     */
    fun <T> queueRun(queue: List<T>, current: Int, group: List<T>): IntRange? {
        if (current !in queue.indices) return null
        val at = { i: Int -> group.indexOf(queue[i]) }
        if (at(current) < 0) return null
        var from = current
        while (from - 1 >= 0 && at(from - 1) in 0 until at(from)) from--
        var to = current
        while (to + 1 < queue.size && at(to + 1) > at(to)) to++
        return if (to > from) from..to else null
    }

    fun totalMs(lengths: List<Long>): Long = lengths.sumOf { it.coerceAtLeast(0) }

    /** Time played in the group: the songs before [playing], then [positionMs] into it. */
    fun elapsedMs(lengths: List<Long>, playing: Int, positionMs: Long): Long {
        if (playing !in lengths.indices) return 0
        val before = lengths.take(playing).sumOf { it.coerceAtLeast(0) }
        return before + positionMs.coerceIn(0, lengths[playing].coerceAtLeast(0))
    }

    /** 0…1 through the group. */
    fun fraction(lengths: List<Long>, playing: Int, positionMs: Long): Double {
        val total = totalMs(lengths)
        if (total <= 0) return 0.0
        return (elapsedMs(lengths, playing, positionMs).toDouble() / total).coerceIn(0.0, 1.0)
    }

    /** Where [fraction] (0…1) of the group falls. The very end lands just before the last song ends. */
    fun spotAt(lengths: List<Long>, fraction: Double): Spot {
        val total = totalMs(lengths)
        if (lengths.isEmpty() || total <= 0) return Spot(0, 0)
        var at = (fraction.coerceIn(0.0, 1.0) * total).toLong()
        for ((i, raw) in lengths.withIndex()) {
            val len = raw.coerceAtLeast(0)
            if (len <= 0) continue
            if (at < len) return Spot(i, at)
            at -= len
        }
        val last = lengths.indexOfLast { it > 0 }
        return Spot(last, (lengths[last] - 1000).coerceAtLeast(0))
    }
}
