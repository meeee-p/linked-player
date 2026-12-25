package com.linkedplayer.app.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.linkedplayer.app.ArtProvider
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import java.util.UUID

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val albumId: Long = 0,
    /** The album's artist tag; blank when the file doesn't have one. */
    val albumArtist: String = "",
    val year: Int = 0,
    /** MediaStore track number: disc * 1000 + track. */
    val track: Int = 0,
    /** When the file was added to the phone, in seconds. */
    val dateAdded: Long = 0,
    /** File path, used to ask Android to re-read tags after an edit. May be null. */
    val path: String? = null,
    /** Genre tag; blank if none (or on Android 10 and older, which don't report it). */
    val genre: String = "",
) {
    val uri: Uri get() = songUri(id)
    val disc: Int get() = track / 1000
    val trackNumber: Int get() = track % 1000

    /** The artist this song is filed under in the library: the album artist when there is one. */
    val libraryArtist: String get() = albumArtist.ifBlank { artist }

    fun toMediaItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    // Art for Android Auto and the media notification.
                    .setArtworkUri(ArtProvider.uri(id))
                    // Known length, for when a stream can't tell the player (converted streams).
                    .setDurationMs(durationMs.takeIf { it > 0 })
                    .build()
            )
            .build()
}

fun songUri(id: Long): Uri =
    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

const val UNKNOWN_ARTIST = "Unknown artist"
const val UNKNOWN_ALBUM = "Unknown album"

/**
 * A linked group: songs that always play back to back, in this order. [color] is a color chosen for its bar
 * (ARGB), and [name] a name given by hand; null is the automatic one (the album art's color, [LinkedNames]).
 */
data class LinkGroup(val id: String, val songIds: List<Long>, val color: Int? = null, val name: String? = null)

/** The library-wide links' songs, for code without a view model (starting a list from a linked song). Kept current by [UserLists]. */
object LibraryLinks {
    @Volatile var groups: List<List<Long>> = emptyList()
}

/**
 * [groups] are links that only apply inside this playlist (they win over library-wide links).
 * [artVersion] is when a custom image was set (0 = none; the image is a file, see [PlaylistArt]).
 */
data class Playlist(
    val id: String,
    val name: String,
    val songIds: List<Long>,
    val groups: List<LinkGroup> = emptyList(),
    val description: String = "",
    val favorite: Boolean = false,
    val artVersion: Long = 0L,
)

data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val year: Int,
    /** In disc and track order. */
    val songs: List<Song>,
) {
    /** The song whose cover is the album's. */
    val coverSong: Long? get() = songs.firstOrNull()?.id
}

data class Artist(
    val name: String,
    /** Oldest first. */
    val albums: List<Album>,
) {
    val songs: List<Song> get() = albums.flatMap { it.songs }
    val coverSong: Long? get() = albums.firstOrNull()?.coverSong
}

object MusicRepository {
    /** The library as the app shows it: the phone's songs and the server's, without copies unless you want to see those. Blocks. */
    class Library(val phone: List<Song>, val server: List<Song>, val songs: List<Song>, val hiddenCopies: Int)

    fun library(context: Context): Library {
        val phone = loadSongs(context)
        val server = RemoteLibrary.songs(context)
        val hide = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("hideStreamingCopies", true)
        val (songs, hidden) = if (hide) Dedup.merge(phone, server) else { Dedup.showAll(); (phone + server) to 0 }
        return Library(phone, server, songs, hidden)
    }

    fun loadSongs(context: Context): List<Song> {
        val songs = ArrayList<Song>()
        val hasAlbumArtist = Build.VERSION.SDK_INT >= 30
        val projection = arrayListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA,
        )
        if (hasAlbumArtist) {
            projection.add(ALBUM_ARTIST_COLUMN)
            projection.add(GENRE_COLUMN)
        }

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection.toTypedArray(), selection, null, null
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val trackCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val albumArtistCol = if (hasAlbumArtist) c.getColumnIndex(ALBUM_ARTIST_COLUMN) else -1
            val genreCol = if (hasAlbumArtist) c.getColumnIndex(GENRE_COLUMN) else -1
            while (c.moveToNext()) {
                val path = c.getString(dataCol)
                if (path != null && (path.contains(Downloads.FOLDER_MARKER) || path.contains(Downloads.OLD_FOLDER_MARKER))) continue
                val artist = c.getString(artistCol)
                val albumArtist = if (albumArtistCol >= 0) c.getString(albumArtistCol) else null
                songs.add(
                    Song(
                        id = c.getLong(idCol),
                        title = c.getString(titleCol) ?: "Unknown title",
                        artist = if (artist.isNullOrBlank() || artist == "<unknown>") UNKNOWN_ARTIST else artist,
                        album = c.getString(albumCol).takeUnless { it.isNullOrBlank() || it == "<unknown>" } ?: UNKNOWN_ALBUM,
                        durationMs = c.getLong(durCol),
                        albumId = c.getLong(albumIdCol),
                        albumArtist = albumArtist.takeUnless { it.isNullOrBlank() || it == "<unknown>" } ?: "",
                        year = c.getInt(yearCol),
                        track = c.getInt(trackCol),
                        dateAdded = c.getLong(addedCol),
                        path = c.getString(dataCol),
                        genre = (if (genreCol >= 0) c.getString(genreCol) else null)
                            ?.takeUnless { it.isBlank() || it == "<unknown>" }?.trim() ?: "",
                    )
                )
            }
        }
        return songs
    }

    private const val ALBUM_ARTIST_COLUMN = "album_artist"
    private const val GENRE_COLUMN = "genre"
}

/**
 * Links, playlists and favorites, as the screens, the player, Auto and the watch bridge use them.
 * Backed by the shared [LibraryData] (a Room database with one copy in memory): loads are instant
 * and saves happen in the background.
 */
class LibraryStore(context: Context) {
    private val app = context.applicationContext

    private fun data() = LibraryData.get(app)

    fun loadGroups(): List<LinkGroup> = data().groups
    fun loadFavorites(): List<Long> = data().favorites
    fun loadFavoriteAlbums(): Set<Long> = data().favoriteAlbums
    fun loadFavoriteArtists(): Set<String> = data().favoriteArtists
    fun loadPlaylists(): List<Playlist> = data().playlists

    fun saveGroups(groups: List<LinkGroup>) =
        LibraryData.update(app, { it.copy(groups = groups) }) { dao, c -> dao.replaceLibraryGroups(c.groups) }

    /** Favorite song ids, newest first. */
    fun saveFavorites(ids: List<Long>) =
        LibraryData.update(app, { it.copy(favorites = ids) }) { dao, c -> dao.replaceFavoriteSongs(c.favorites) }

    fun saveFavoriteAlbums(ids: Set<Long>) =
        LibraryData.update(app, { it.copy(favoriteAlbums = ids) }) { dao, c -> dao.replaceFavoriteAlbums(c.favoriteAlbums) }

    /** Favorite artists, by sort key. */
    fun saveFavoriteArtists(keys: Set<String>) =
        LibraryData.update(app, { it.copy(favoriteArtists = keys) }) { dao, c -> dao.replaceFavoriteArtists(c.favoriteArtists) }

    fun savePlaylists(playlists: List<Playlist>) =
        LibraryData.update(app, { it.copy(playlists = playlists) }) { dao, c -> dao.replacePlaylists(c.playlists) }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}
