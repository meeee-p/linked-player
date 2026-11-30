package com.linkedplayer.desktop

/**
 * Linked songs in a list: songs next to each other in the same group are one block (moved as one,
 * one drag handle on the first song), and playing a song in the middle of a group starts the group
 * from its first song. Same rules as the phones (pure, tested in DesktopLogicTest).
 */
object LinkedBlocks {
    /** The block (index range) holding [index]. */
    fun blockAt(ids: List<String>, index: Int, groupOf: (String) -> String?): IntRange {
        val g = groupOf(ids[index]) ?: return index..index
        var s = index
        while (s > 0 && groupOf(ids[s - 1]) == g) s--
        var e = index
        while (e < ids.lastIndex && groupOf(ids[e + 1]) == g) e++
        return s..e
    }

    /** The list cut into blocks, in order. */
    fun blocks(ids: List<String>, groupOf: (String) -> String?): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < ids.size) { val b = blockAt(ids, i, groupOf); out += b; i = b.last + 1 }
        return out
    }

    /** Moves [songId]'s block past [targetId]'s block, toward it. */
    fun move(ids: List<String>, songId: String, targetId: String, groupOf: (String) -> String?): List<String> {
        val from = ids.indexOf(songId)
        val to = ids.indexOf(targetId)
        if (from < 0 || to < 0 || from == to) return ids
        val own = blockAt(ids, from, groupOf)
        val target = blockAt(ids, to, groupOf)
        if (own == target || to in own) return ids
        val moving = ids.subList(own.first, own.last + 1)
        val rest = ids.filterIndexed { i, _ -> i !in own }
        val insertAt = if (target.first > own.last) target.last - moving.size + 1 else target.first
        return rest.toMutableList().apply { addAll(insertAt, moving) }
    }

    /** Where to start playing [ids] from [start] so a linked group plays from its first song. */
    fun arrange(ids: List<String>, start: Int, group: (String) -> List<String>?): Pair<List<String>, Int> {
        val id = ids.getOrNull(start) ?: return ids to start
        val g = group(id) ?: return ids to start
        val before = g.subList(0, g.indexOf(id).coerceAtLeast(0)).filter { it in ids }
        if (before.isEmpty()) return ids to start
        if (start >= before.size && ids.subList(start - before.size, start) == before) return ids to start - before.size
        val out = ids.toMutableList()
        var at = start
        for (b in before) {
            val i = out.indexOf(b)
            if (i >= 0) { out.removeAt(i); if (i < at) at-- }
        }
        out.addAll(at, before)
        return out to at
    }
}

/** "#RRGGBB" text to and from colors. */
object HexColor {
    fun parse(text: String): Int? {
        var t = text.trim().removePrefix("#")
        if (t.length == 3) t = t.map { "$it$it" }.joinToString("")
        if (t.length == 8) t = t.substring(2)
        if (t.length != 6 || t.any { it.lowercaseChar() !in "0123456789abcdef" }) return null
        return (0xFF000000 or t.toLong(16)).toInt()
    }

    fun format(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)
}
