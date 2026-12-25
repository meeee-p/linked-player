package com.linkedplayer.app.library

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

    fun sortSongs(songs: List<Song>, sort: SongSort): List<Song> = when (sort) {
        // Artist, then the album's year and name, then the album's track order.
        SongSort.Artist -> {
            // The album's year, not the song's: one without a year would leave its album.
            val years = HashMap<Long, Int>()
            for (s in songs) years.merge(s.albumId, s.year, ::maxOf)
            songs.sortedByKeys({ nameKey(it.libraryArtist) }, { yearKey(years.getValue(it.albumId)) }, { nameKey(it.album) }, { it.albumId }, { it.track }, { nameKey(it.title) })
        }
        SongSort.Title -> songs.sortedByKeys({ nameKey(it.title) }, { nameKey(it.libraryArtist) })
        SongSort.RecentlyAdded -> songs.sortedWith(compareByDescending<Song> { it.dateAdded }.then(trackOrder))
    }

    /** Sorted by [keys], the first one first. Each is worked out once per item: making name keys over and over is slow. */
    private fun <T> List<T>.sortedByKeys(vararg keys: (T) -> Comparable<*>): List<T> =
        map { item -> item to keys.map { it(item) } }
            .sortedWith { (_, a), (_, b) -> a.indices.firstNotNullOfOrNull { i -> compareValues(a[i], b[i]).takeIf { it != 0 } } ?: 0 }
            .map { it.first }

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
