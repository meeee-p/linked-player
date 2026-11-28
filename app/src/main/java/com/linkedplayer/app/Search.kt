package com.linkedplayer.app

import java.text.Normalizer

/** Searches the whole library at once. Ignores case and accents; every word must match. */
object LibrarySearch {
    class Results(
        val songs: List<Song>,
        val artists: List<Artist>,
        val albums: List<Album>,
        val playlists: List<Playlist>,
        val genres: List<Genre>,
    ) {
        val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty() && genres.isEmpty()
    }

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** Song text to search, worked out once per library load. */
    class Index(songs: List<Song>) {
        val entries: List<Pair<Song, String>> = songs.map {
            it to norm("${it.title} ${it.artist} ${it.album} ${it.albumArtist} ${it.genre}")
        }
    }

    fun search(
        query: String,
        index: Index,
        artists: List<Artist>,
        albums: List<Album>,
        playlists: List<Playlist>,
        genres: List<Genre>,
    ): Results {
        val words = norm(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return Results(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        fun matches(text: String) = words.all { text.contains(it) }
        // Names that start with what you typed come first.
        fun rank(name: String) = if (norm(name).startsWith(words.first())) 0 else 1

        return Results(
            songs = index.entries.filter { matches(it.second) }.map { it.first }
                .sortedWith(compareBy({ rank(it.title) }, { Sorting.nameKey(it.title) })).take(60),
            artists = artists.filter { matches(norm(it.name)) }
                .sortedWith(compareBy({ rank(it.name) }, { Sorting.nameKey(it.name) })).take(10),
            albums = albums.filter { matches(norm("${it.title} ${it.artist}")) }
                .sortedWith(compareBy({ rank(it.title) }, { Sorting.nameKey(it.title) })).take(20),
            playlists = playlists.filter { matches(norm(it.name)) }.take(10),
            genres = genres.filter { matches(norm(it.name)) }.take(10),
        )
    }
}
