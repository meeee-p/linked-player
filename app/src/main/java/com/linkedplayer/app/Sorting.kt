package com.linkedplayer.app

/** Light, dark, or follow the phone. */
enum class ThemeMode(val label: String) { System("Match phone"), Light("Light"), Dark("Dark") }

/** Volume leveling (ReplayGain) mode. */
enum class Leveling(val label: String) { Off("Off"), Track("By song"), Album("By album") }

/** Ways to sort the Songs list. */
enum class SongSort(val label: String) {
    Title("Title"),
    Artist("Artist (albums in order)"),
    RecentlyAdded("Recently added"),
}

/** Ways to sort the Albums grid. */
enum class AlbumSort(val label: String) {
    YearNewest("Year, newest first"),
    YearOldest("Year, oldest first"),
    Artist("Artist"),
    RecentlyAdded("Recently added"),
}

object Sorting {

    /** Sort key that ignores case and a leading "The ", so "The Beatles" sorts under B. */
    fun nameKey(s: String): String = com.linkedplayer.shared.nameKey(s)

    /** Unknown years (0) go after known ones. */
    private fun yearKey(year: Int): Int = if (year > 0) year else Int.MAX_VALUE

    /** Order inside one album: disc, then track number, then title. */
    val trackOrder: Comparator<Song> =
        compareBy<Song>({ it.disc }, { it.trackNumber }, { nameKey(it.title) })

    fun sortSongs(songs: List<Song>, sort: SongSort): List<Song> {
        val cmp: Comparator<Song> = when (sort) {
            // Artist, then album year, then album name, then the album's track order.
            SongSort.Artist -> compareBy<Song>(
                { nameKey(it.libraryArtist) }, { yearKey(it.year) }, { nameKey(it.album) }, { it.albumId }
            ).then(trackOrder)

            SongSort.Title -> compareBy<Song>({ nameKey(it.title) }, { nameKey(it.libraryArtist) })

            SongSort.RecentlyAdded -> compareByDescending<Song> { it.dateAdded }.then(trackOrder)
        }
        return songs.sortedWith(cmp)
    }

    fun sortAlbums(albums: List<Album>, sort: AlbumSort): List<Album> = when (sort) {
        AlbumSort.YearNewest -> albums.sortedWith(compareBy({ if (it.year > 0) -it.year else Int.MAX_VALUE }, { nameKey(it.artist) }, { nameKey(it.title) }))
        AlbumSort.YearOldest -> albums.sortedWith(compareBy({ yearKey(it.year) }, { nameKey(it.artist) }, { nameKey(it.title) }))
        AlbumSort.Artist -> albums.sortedWith(compareBy({ nameKey(it.artist) }, { yearKey(it.year) }, { nameKey(it.title) }))
        AlbumSort.RecentlyAdded -> albums.sortedByDescending { a -> a.songs.maxOfOrNull { it.dateAdded } ?: 0L }
    }

    /** Groups songs into albums, sorted by artist, then year, then album name. */
    fun albums(songs: List<Song>): List<Album> =
        songs.groupBy { it.albumId }
            .map { (id, list) ->
                val tracks = list.sortedWith(trackOrder)
                val first = tracks.first()
                Album(
                    id = id,
                    title = first.album,
                    artist = first.libraryArtist,
                    year = list.maxOf { it.year },
                    songs = tracks,
                )
            }
            .sortedWith(compareBy({ nameKey(it.artist) }, { yearKey(it.year) }, { nameKey(it.title) }))

    /** Groups songs by genre, A to Z; songs in artist / year / album order. */
    fun genres(songs: List<Song>): List<Genre> =
        songs.filter { it.genre.isNotBlank() }
            .groupBy { it.genre.trim().lowercase() }
            .map { (_, list) -> Genre(list.first().genre.trim(), sortSongs(list, SongSort.Artist)) }
            .sortedBy { nameKey(it.name) }

    /** Groups albums by artist, A to Z; each artist's albums oldest first. */
    fun artists(albums: List<Album>): List<Artist> =
        albums.groupBy { nameKey(it.artist) }
            .map { (_, list) ->
                Artist(
                    name = list.first().artist,
                    albums = list.sortedWith(compareBy({ yearKey(it.year) }, { nameKey(it.title) })),
                )
            }
            .sortedBy { nameKey(it.name) }
}
