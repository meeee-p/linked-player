package com.linkedplayer.app

import java.text.Normalizer

/**
 * Matches Last.fm tracks (artist, title) to songs on the phone, forgiving differences
 * in case, accents, punctuation, "The", and extras like "(Remastered 2011)" or " - Live".
 */
class LovedMatcher(songs: List<Song>) {
    private val exact = HashMap<String, Song>()
    private val loose = HashMap<String, Song>()

    init {
        for (song in songs) {
            for (artist in setOf(song.artist, song.libraryArtist)) {
                exact.putIfAbsent(key(artist, song.title), song)
                loose.putIfAbsent(looseKey(artist, song.title), song)
            }
        }
    }

    fun find(artist: String, title: String): Song? =
        exact[key(artist, title)] ?: loose[looseKey(artist, title)]

    companion object {
        private fun norm(s: String): String {
            val plain = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")      // é -> e
                .replace("&", " and ")
                .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                .trim()
            return if (plain.startsWith("the ")) plain.substring(4) else plain
        }

        /** Drops "(…)", "[…]" and anything after " - " (remaster, live, feat. notes). */
        private fun stripExtras(title: String): String =
            title.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").substringBefore(" - ").ifBlank { title }

        fun key(artist: String, title: String) = norm(artist) + "|" + norm(title)
        fun looseKey(artist: String, title: String) = norm(artist) + "|" + norm(stripExtras(title))
    }
}
