package com.linkedplayer.app.library

/**
 * Drag-to-reorder that keeps linked songs together: songs next to each other in the same linked
 * group move as one block, and other blocks are only ever jumped over whole, never split.
 */
object LinkedMove {

    /** The block (index range) holding [index]: the run of neighbours in the same group. */
    fun blockAt(ids: List<Long>, index: Int, groupOf: (Long) -> String?): IntRange {
        val g = groupOf(ids[index]) ?: return index..index
        var start = index
        while (start > 0 && groupOf(ids[start - 1]) == g) start--
        var end = index
        while (end < ids.lastIndex && groupOf(ids[end + 1]) == g) end++
        return start..end
    }

    /** The list cut into its blocks, in order (each linked run, or a single song). */
    fun blocks(ids: List<Long>, groupOf: (Long) -> String?): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < ids.size) {
            val block = blockAt(ids, i, groupOf)
            out += block
            i = block.last + 1
        }
        return out
    }

    /** Ids that move together with [songId]: its block, or just itself. */
    fun companions(ids: List<Long>, songId: Long, groupOf: (Long) -> String?): Set<Long> {
        val i = ids.indexOf(songId)
        if (i < 0) return emptySet()
        return blockAt(ids, i, groupOf).map { ids[it] }.toSet()
    }

    /**
     * Songs the dragged song can be dropped on while dragging [draggedId]: for each other block,
     * its far edge (last song of blocks below, first song of blocks above). Requiring the far edge
     * means you drag past a whole group before it moves, so the list never flickers back and forth.
     */
    fun dropTargets(ids: List<Long>, draggedId: Long, groupOf: (Long) -> String?): Set<Long> {
        val from = ids.indexOf(draggedId)
        if (from < 0) return emptySet()
        val own = blockAt(ids, from, groupOf)
        val targets = HashSet<Long>()
        var i = 0
        while (i < ids.size) {
            val block = blockAt(ids, i, groupOf)
            if (block != own) {
                targets += if (block.first > own.last) ids[block.last] else ids[block.first]
            }
            i = block.last + 1
        }
        return targets
    }

    /**
     * Moves [songId]'s block past [targetId]'s block, toward the target. Returns [ids] unchanged
     * when the move makes no sense (unknown ids, or both in the same block).
     */
    fun move(ids: List<Long>, songId: Long, targetId: Long, groupOf: (Long) -> String?): List<Long> {
        val from = ids.indexOf(songId)
        val to = ids.indexOf(targetId)
        if (from < 0 || to < 0 || from == to) return ids
        val own = blockAt(ids, from, groupOf)
        val target = blockAt(ids, to, groupOf)
        if (own == target || to in own) return ids
        val moving = ids.subList(own.first, own.last + 1)
        val rest = ids.filterIndexed { i, _ -> i !in own }
        // Where the target block ends (moving down) or starts (moving up), once ours is taken out.
        val insertAt = if (target.first > own.last) target.last - moving.size + 1 else target.first
        return rest.toMutableList().apply { addAll(insertAt, moving) }
    }
}
