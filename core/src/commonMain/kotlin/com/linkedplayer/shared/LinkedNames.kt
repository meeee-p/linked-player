package com.linkedplayer.shared

/**
 * Names for linked groups. A group without a name of its own is called after its songs: "Intro →
 * Song" for two, "Intro → … → Finale" for more. Every app uses this (the Rust app has a copy in
 * `core/linked.rs`), so a group reads the same everywhere.
 */
object LinkedNames {
    /** The automatic name, from the group's song titles in play order. */
    fun auto(titles: List<String>): String {
        val t = titles.map { it.trim() }.filter { it.isNotEmpty() }
        return when (t.size) {
            0 -> "Linked songs"
            1 -> t[0]
            2 -> "${t[0]} → ${t[1]}"
            else -> "${t.first()} → … → ${t.last()}"
        }
    }

    /** The name shown: the one given by hand, else [auto]. */
    fun shown(name: String?, titles: List<String>): String = name?.trim()?.takeIf { it.isNotEmpty() } ?: auto(titles)

    /**
     * The Linked page's search: every typed word is in the group's name (its own or the automatic
     * one) or in one of its songs' titles or artists (any case).
     */
    fun matches(query: String, name: String?, titles: List<String>, artists: List<String>): Boolean {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return true
        val text = (listOf(shown(name, titles)) + titles + artists).joinToString(" ").lowercase()
        return words.all { it in text }
    }
}
