package com.linkedplayer.app.player

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.linkedplayer.app.ArtProvider
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LibraryStore
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.LinkedShuffle
import com.linkedplayer.app.library.MusicRepository
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.shared.songCount

/**
 * The music library as Android Auto browses it: tabs for Playlists, Albums, Artists and Songs.
 *
 * Media ids:
 * - `tab:<name>`, `album:<id>`, `artist:<name>`, `playlist:<id>`, `smart:fav|recent` — folders
 * - `play:<context>|<songId>` — a song played within its list (album, playlist, …)
 * - `shuffle:<context>` — shuffles a whole list, keeping linked songs together
 */
class AutoLibrary(private val context: Context) {
    @Volatile private var snapshot: Snapshot? = null

    private class Snapshot(
        val songs: List<Song>,
        val byId: Map<Long, Song>,
        val albums: List<Album>,
        val artists: List<Artist>,
        val playlists: List<Playlist>,
        val favorites: List<Long>,
        val groups: List<LinkGroup>,
    )

    /** Reloads the library (blocking). */
    fun refresh() {
        val songs = MusicRepository.library(context).songs
        val albums = Sorting.albums(songs)
        val store = LibraryStore(context)
        snapshot = Snapshot(
            songs, songs.associateBy { it.id }, albums, Sorting.artists(albums),
            store.loadPlaylists(), store.loadFavorites(), store.loadGroups(),
        )
    }

    private fun data(): Snapshot = snapshot ?: run { refresh(); snapshot!! }

    // ---- Browsing ----

    fun root(): MediaItem = folder(ROOT, "Linked Player", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)

    fun item(id: String): MediaItem? = when {
        id == ROOT -> root()
        id.startsWith("play:") -> songFor(id)?.let { (ctx, song) -> songItem(song, ctx) }
        else -> children(id)?.let { folder(id, title(id), null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) }
    }

    fun children(id: String): List<MediaItem>? {
        val d = data()
        return when {
            id == ROOT -> listOf(
                folder("tab:playlists", "Playlists", null, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder("tab:albums", "Albums", null, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, grid = true),
                folder("tab:artists", "Artists", null, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                folder("tab:songs", "Songs", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
            )
            id == "tab:playlists" -> buildList {
                if (d.favorites.isNotEmpty()) add(folder("smart:fav", "Favorite Songs", d.favorites.firstOrNull(), MediaMetadata.MEDIA_TYPE_PLAYLIST))
                add(folder("smart:recent", "Recently Added", null, MediaMetadata.MEDIA_TYPE_PLAYLIST))
                d.playlists.sortedByDescending { it.favorite }.forEach { add(folder("playlist:${it.id}", it.name, it.songIds.firstOrNull(), MediaMetadata.MEDIA_TYPE_PLAYLIST, subtitle = songCount(it.songIds.size))) }
            }
            id == "tab:albums" -> d.albums.map {
                folder("album:${it.id}", it.title, it.songs.firstOrNull()?.id, MediaMetadata.MEDIA_TYPE_ALBUM, subtitle = it.artist)
            }
            id == "tab:artists" -> d.artists.map {
                folder("artist:${it.name}", it.name, it.albums.firstOrNull()?.songs?.firstOrNull()?.id, MediaMetadata.MEDIA_TYPE_ARTIST,
                    subtitle = if (it.albums.size == 1) "1 album" else "${it.albums.size} albums")
            }
            id.startsWith("artist:") -> {
                val artist = d.artists.firstOrNull { it.name == id.removePrefix("artist:") } ?: return null
                listOf(shuffleItem(id, "Shuffle ${artist.name}")) + artist.albums.map {
                    folder("album:${it.id}", it.title, it.songs.firstOrNull()?.id, MediaMetadata.MEDIA_TYPE_ALBUM,
                        subtitle = it.year.takeIf { y -> y > 0 }?.toString())
                }
            }
            else -> {
                val songs = songsFor(id) ?: return null
                val shuffle = if (songs.size > 1) listOf(shuffleItem(id, "Shuffle")) else emptyList()
                shuffle + songs.map { songItem(it, id) }
            }
        }
    }

    /** The songs with these [ids], each once (a phone song and its hidden server copy are one). */
    private fun songs(ids: List<Long>): List<Song> = ids.mapNotNull(::song).distinctBy { it.id }

    /** The songs of a list, in playing order; null if [id] isn't a song list. */
    private fun songsFor(id: String): List<Song>? {
        val d = data()
        return when {
            id == "tab:songs" -> Sorting.sortSongs(d.songs, songSort())
            id == "smart:fav" -> songs(d.favorites)
            id == "smart:recent" -> d.songs.sortedByDescending { it.dateAdded }.take(100)
            id.startsWith("album:") -> d.albums.firstOrNull { it.id.toString() == id.removePrefix("album:") }?.songs
            id.startsWith("artist:") -> d.artists.firstOrNull { it.name == id.removePrefix("artist:") }?.songs
            id.startsWith("playlist:") -> d.playlists.firstOrNull { it.id == id.removePrefix("playlist:") }?.let { songs(it.songIds) }
            else -> null
        }
    }

    private fun title(id: String): String = when {
        id == "tab:songs" -> "Songs"
        id == "smart:fav" -> "Favorite Songs"
        id == "smart:recent" -> "Recently Added"
        id.startsWith("album:") -> data().albums.firstOrNull { it.id.toString() == id.removePrefix("album:") }?.title ?: "Album"
        id.startsWith("artist:") -> id.removePrefix("artist:")
        id.startsWith("playlist:") -> data().playlists.firstOrNull { it.id == id.removePrefix("playlist:") }?.name ?: "Playlist"
        else -> id.substringAfter(':').replaceFirstChar { it.uppercase() }
    }

    private fun songSort(): SongSort {
        val name = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("songSort", null)
        return SongSort.entries.firstOrNull { it.name == name } ?: SongSort.Artist
    }

    // ---- Playing ----

    /** A list to play from [start]. [queuedAs]: its own order, when [songs] is shuffled. [playlistId]: the playlist it is. */
    class ToPlay(val songs: List<Song>, val start: Int = 0, val queuedAs: List<Song>? = null, val playlistId: String? = null)

    private fun playlistId(ctx: String): String? = ctx.takeIf { it.startsWith("playlist:") }?.removePrefix("playlist:")

    /**
     * What to play when Auto picks [id]: the whole list it came from, starting at that song, or the
     * list shuffled. Null if [id] isn't one of ours.
     */
    fun expand(id: String): ToPlay? {
        val d = data()
        if (id.startsWith("shuffle:")) {
            val ctx = id.removePrefix("shuffle:")
            val songs = songsFor(ctx) ?: return null
            return shuffled(songs, ctx)
        }
        val (ctx, song) = songFor(id) ?: return d.byId[id.toLongOrNull()]?.let { ToPlay(listOf(it)) }
        val songs = songsFor(ctx) ?: listOf(song)
        return ToPlay(songs, songs.indexOfFirst { it.id == song.id }.coerceAtLeast(0), playlistId = playlistId(ctx))
    }

    private fun shuffled(songs: List<Song>, ctx: String): ToPlay {
        val playlist = playlistId(ctx)
        val links = data().playlists.firstOrNull { it.id == playlist }?.groups.orEmpty() + data().groups
        val smart = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("smartShuffle", true)
        return ToPlay(LinkedShuffle.shuffle(songs, links, smart, PlayStats.load(context)), queuedAs = songs, playlistId = playlist)
    }

    /** "Play X" by voice: an artist, album, playlist or song whose name matches. */
    fun forVoice(query: String): ToPlay {
        val d = data()
        val q = query.trim()
        fun String.isIt() = equals(q, ignoreCase = true)
        if (q.isEmpty()) return shuffled(d.songs, "tab:songs")
        d.artists.firstOrNull { it.name.isIt() }?.let { return shuffled(it.songs, "artist:${it.name}") }
        d.albums.firstOrNull { it.title.isIt() }?.let { return ToPlay(it.songs) }
        d.playlists.firstOrNull { it.name.isIt() }?.let { return ToPlay(songs(it.songIds), playlistId = it.id) }
        return ToPlay(search(q))
    }

    fun search(query: String): List<Song> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return data().songs.filter { s -> listOf(s.title, s.artist, s.album).any { it.contains(q, ignoreCase = true) } }
            .sortedByDescending { it.title.startsWith(q, ignoreCase = true) }.take(100)
    }

    fun searchItems(query: String): List<MediaItem> = search(query).map { songItem(it, "search") }

    fun song(id: Long): Song? = data().byId.let { it[id] ?: it[Dedup.canonical(id)] }

    private fun songFor(id: String): Pair<String, Song>? {
        if (!id.startsWith("play:")) return null
        val body = id.removePrefix("play:")
        val ctx = body.substringBeforeLast('|')
        val song = body.substringAfterLast('|').toLongOrNull()?.let(::song) ?: return null
        return ctx to song
    }

    // ---- Items ----

    private fun folder(id: String, title: String, artSongId: Long?, type: Int, subtitle: String? = null, grid: Boolean = false): MediaItem {
        val extras = Bundle().apply {
            putInt(CONTENT_STYLE_BROWSABLE, if (grid) STYLE_GRID else STYLE_LIST)
            putInt(CONTENT_STYLE_PLAYABLE, STYLE_LIST)
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artSongId?.let { ArtProvider.uri(it) })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    private fun shuffleItem(ctx: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId("shuffle:$ctx")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle("Linked songs stay together")
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .build()
            )
            .build()

    private fun songItem(song: Song, ctx: String): MediaItem =
        MediaItem.Builder()
            .setMediaId("play:$ctx|${song.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .setSubtitle(song.artist)
                    .setArtworkUri(ArtProvider.uri(song.id))
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    companion object {
        const val ROOT = "root"
        // Android Auto layout hints.
        const val CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val STYLE_LIST = 1
        const val STYLE_GRID = 2

        fun rootExtras() = Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putInt(CONTENT_STYLE_BROWSABLE, STYLE_LIST)
            putInt(CONTENT_STYLE_PLAYABLE, STYLE_LIST)
        }
    }
}
