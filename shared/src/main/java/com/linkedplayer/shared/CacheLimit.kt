package com.linkedplayer.shared

import java.io.File

/**
 * Song cache sizes. [NO_LIMIT] (0 MB) means "as big as it likes": the cache may then use the
 * device's free space, minus [KEEP_FREE] so the phone or watch never fills up because of it.
 * Read when the cache opens (sizes apply at the next start).
 */
object CacheLimit {
    const val NO_LIMIT = 0
    const val KEEP_FREE = 2L shl 30 // 2 GB

    /** The most the cache in [dir] may hold for a setting of [mb] megabytes. */
    fun bytes(mb: Int, dir: File): Long {
        if (mb != NO_LIMIT) return mb * 1024L * 1024L
        dir.mkdirs()
        val used = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return bytesFor(used, dir.usableSpace)
    }

    /** Pure part of [bytes]: what's in the cache now plus free space, less what must stay free. */
    fun bytesFor(used: Long, free: Long): Long = maxOf(256L shl 20, used + free - KEEP_FREE)

    fun label(mb: Int): String = when {
        mb == NO_LIMIT -> "No limit"
        mb >= 1024 -> "${mb / 1024} GB"
        else -> "$mb MB"
    }
}
