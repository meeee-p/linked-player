package com.linkedplayer.shared

/**
 * The duplicate finder: songs that are probably the same recording more than once in the library
 * (the same title and artist, within 3 seconds of each other). "Remastered", "2011 Remaster" and
 * similar notes in brackets or after a dash don't count, so a remaster and the original are found
 * too; live versions, remixes, demos and edits do count, so they're never called duplicates.
 *
 * Server copies of songs that are also on the device are hidden before this (Dedup), so what's
 * found here is really there twice.
 */
object Duplicates {
    /** What the finder needs to know about a song. */
    data class Item(val id: String, val title: String, val artist: String, val album: String, val seconds: Int)

    /** One set of duplicates: [sameAlbum] when they're all on the same album (true doubles). */
    data class Group(val title: String, val artist: String, val ids: List<String>, val sameAlbum: Boolean)

    private val notes = Regex("""\s*[(\[][^)\]]*(remaster|deluxe|bonus|expanded|anniversary|mono|stereo)[^)\]]*[)\]]\s*""", RegexOption.IGNORE_CASE)
    private val dashNote = Regex("""\s+-\s+[^-]*(remaster|mono|stereo)[^-]*$""", RegexOption.IGNORE_CASE)
    private val different = Regex("""\b(live|remix|mix|demo|edit|acoustic|instrumental|version|karaoke|reprise|session|take)\b""", RegexOption.IGNORE_CASE)

    /** A title without remaster/edition notes, for comparing. */
    fun titleKey(title: String): String {
        var t = title.replace(notes, " ").replace(dashNote, "")
        t = t.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        return t
    }

    /** The first artist ("A feat. B", "A & B" and "A, B" count as A), for comparing. */
    fun artistKey(artist: String): String =
        nameKey(artist.split(Regex("""\s+(feat\.?|ft\.?|featuring|with|&|and|x)\s+|,|;|/""", RegexOption.IGNORE_CASE)).first())
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** The duplicate groups among [items], by title. [toleranceSec]: how far apart the lengths may be. */
    fun find(items: List<Item>, toleranceSec: Int = 3): List<Group> {
        val out = mutableListOf<Group>()
        val byKey = items.filter { it.title.isNotBlank() }.groupBy { titleKey(it.title) + "\u0000" + artistKey(it.artist) }
        for ((_, same) in byKey) {
            if (same.size < 2) continue
            // A live/remix/demo title is only a duplicate of another with the same words (handled by the key);
            // here, split by length: songs more than [toleranceSec] apart are different recordings.
            val sorted = same.sortedBy { it.seconds }
            var cluster = mutableListOf(sorted.first())
            fun flush() {
                if (cluster.size >= 2) {
                    val first = cluster.first()
                    out += Group(first.title, first.artist, cluster.map { it.id }, cluster.map { nameKey(it.album) }.distinct().size == 1)
                }
            }
            for (s in sorted.drop(1)) {
                val unknown = s.seconds <= 0 || cluster.last().seconds <= 0
                if (unknown || s.seconds - cluster.last().seconds <= toleranceSec) cluster += s
                else { flush(); cluster = mutableListOf(s) }
            }
            flush()
        }
        return out.sortedWith(compareBy({ nameKey(it.title) }, { nameKey(it.artist) }))
    }

    /** Whether a title is a different take (live, remix, …): shown on the page so it's clear why two stay apart. */
    fun isVariant(title: String): Boolean = different.containsMatchIn(title)
}
