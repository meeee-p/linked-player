package com.linkedplayer.app.common

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

// How the app writes lengths and sizes.

/** "3:07": a song length or position (minutes:seconds). */
internal fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** "3.4 MB", "48 MB" or "1.2 GB". */
internal fun sizeText(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) "%.1f GB".format(mb / 1024) else if (mb >= 10) "%.0f MB".format(mb) else "%.1f MB".format(mb)
}

/** "just now", "5 min ago", "2 hr ago", "yesterday", "3 days ago". */
internal fun playedAgo(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} hr ago"
        min < 48 * 60 -> "yesterday"
        else -> "${min / (24 * 60)} days ago"
    }
}
