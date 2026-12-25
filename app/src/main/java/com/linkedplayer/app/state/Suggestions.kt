package com.linkedplayer.app.state

import android.content.Context
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.ArtLoader
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.InfoField
import com.linkedplayer.app.library.MusicBrainz
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.library.Suggested
import com.linkedplayer.app.library.TagEdit
import com.linkedplayer.app.library.TagSuggest
import com.linkedplayer.app.library.Tags
import com.linkedplayer.app.library.UNKNOWN_ALBUM
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.ui.parts.PreparedArt
import com.linkedplayer.app.ui.parts.prepareArt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the Suggest Info page found for the missing tags and covers of the phone's songs (or of
 * [onlyAlbum]'s), and which of it is ticked. Main thread.
 */
internal class Suggestions(private val context: Context, private val onlyAlbum: Long?) {
    private var albums = emptyMap<Long, Album>()
    private var songs by mutableStateOf(emptyList<Song>())
    /** The songs that miss something. */
    var needy by mutableStateOf(emptyList<Song>())
        private set
    private var withoutCover by mutableStateOf(emptySet<Long>())

    /** From the rest of the album, and from the file's name: null until it's worked out. */
    private var local by mutableStateOf<Map<Long, Pair<Tags, Tags>>?>(null)
    private var online by mutableStateOf(emptyMap<Long, Tags>())
    /** MusicBrainz's covers, for albums without one. */
    var covers by mutableStateOf(emptyMap<Long, PreparedArt>())
        private set

    val ready: Boolean get() = local != null
    val canLookUp: Boolean get() = ready && (needy.isNotEmpty() || withoutCover.isNotEmpty())
    /** Which album of how many MusicBrainz is being asked about. */
    var lookingUp by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    /** How the last look-up went; null before the first one. */
    var result by mutableStateOf<String?>(null)
        private set

    /** The best suggestion for each missing tag, by song. */
    val found: Map<Long, Map<InfoField, Suggested>> by derivedStateOf {
        needy.mapNotNull { song ->
            val (album, path) = local?.get(song.id) ?: return@mapNotNull null
            TagSuggest.combine(album, path, online[song.id].orEmpty()).takeIf { it.isNotEmpty() }?.let { song.id to it }
        }.toMap()
    }

    /** The songs there's something for, by album. */
    val byAlbum: List<Pair<Album?, List<Song>>> by derivedStateOf {
        (needy.filter { it.id in found } + songs.filter { it.albumId in covers }).distinctBy { it.id }.groupBy { it.albumId }.map { (id, list) -> albums[id] to list }
    }

    /** Looks at the library as it is now: what's missing, and what the phone itself can say about it. */
    suspend fun read(all: List<Song>, allAlbums: List<Album>) {
        albums = allAlbums.associateBy { it.id }
        val list = if (onlyAlbum != null) albums[onlyAlbum]?.songs.orEmpty() else Sorting.sortSongs(all, SongSort.Artist)
        // Only songs on the phone: server songs are fixed on the server.
        songs = list.filter { !RemoteLibrary.isRemote(it.id) }
        needy = songs.filter { TagSuggest.missing(it).isNotEmpty() }
        local = withContext(Dispatchers.Default) { needy.associate { it.id to (TagSuggest.fromAlbum(it, albums[it.albumId]) to TagSuggest.fromPath(it)) } }
        withoutCover = withContext(Dispatchers.IO) {
            songs.distinctBy { it.albumId }.filter { runCatching { ArtLoader.load(context, it.id, 96) == null }.getOrDefault(false) }.map { it.albumId }.toSet()
        }
        // A single album: look it up straight away.
        if (onlyAlbum != null && result == null) lookUp()
    }

    /** Asks MusicBrainz about every album that misses something. */
    suspend fun lookUp() {
        if (lookingUp != null) return
        result = null
        val wanted = (needy.map { it.albumId } + withoutCover).distinct().mapNotNull(albums::get)
        var matched = 0
        var failed = 0
        try {
            wanted.forEachIndexed { i, album ->
                lookingUp = i to wanted.size
                try {
                    if (lookUp(album)) matched++
                } catch (e: CancellationException) {
                    throw e // the page was closed
                } catch (_: Exception) {
                    failed++
                }
            }
        } finally {
            lookingUp = null
        }
        result = when {
            wanted.isEmpty() -> "Nothing to look up."
            failed == wanted.size -> "Couldn't reach MusicBrainz. Check your internet connection."
            matched == 0 -> "MusicBrainz didn't find these albums."
            failed > 0 -> "Done. $failed couldn't be looked up."
            else -> "Done."
        }
    }

    private suspend fun <T> ask(question: MusicBrainz.() -> T): T = withContext(Dispatchers.IO) { MusicBrainz.question() }

    private suspend fun lookUp(album: Album): Boolean {
        val missing = needy.filter { it.albumId == album.id }
        if (album.title.isBlank() || album.title == UNKNOWN_ALBUM) {
            // No album name: look each song up on its own.
            return missing.filter { InfoField.Title !in TagSuggest.missing(it) }.count { song ->
                val (release, track) = ask { findSong(song.title, song.artist) } ?: return@count false
                online = online + (song.id to TagSuggest.fromMusicBrainz(song, release, track))
                true
            } > 0
        }
        val release = ask { findRelease(album.title, album.artist, album.songs.size) } ?: return false
        val tracks = MusicBrainz.match(album.songs, release)
        online = online + missing.associate { it.id to TagSuggest.fromMusicBrainz(it, release, tracks[it.id]) }
        if (album.id in withoutCover && release.hasFrontArt) ask { coverArt(release.id)?.let { prepareArt(it) } }?.let { covers = covers + (album.id to it) }
        return true
    }

    // ---- Choosing ----

    /** Everything starts ticked; these were unticked. */
    private val unticked = mutableStateMapOf<String, Unit>()

    fun keyOf(song: Song, field: InfoField) = "${song.id}:${field.name}"
    fun coverKey(album: Long) = "art:$album"
    fun ticked(key: String) = key !in unticked
    fun toggle(key: String) { if (unticked.remove(key) == null) unticked[key] = Unit }

    val chosen: Int get() = needy.sumOf { song -> found[song.id].orEmpty().keys.count { ticked(keyOf(song, it)) } } + covers.keys.count { ticked(coverKey(it)) }

    /** What's ticked, as what to save into each song. */
    fun edits(): List<Pair<Song, TagEdit>> = songs.mapNotNull { song ->
        val tags = found[song.id].orEmpty().filterKeys { ticked(keyOf(song, it)) }
        val cover = covers[song.albumId]?.takeIf { ticked(coverKey(song.albumId)) }
        if (tags.isEmpty() && cover == null) return@mapNotNull null
        fun tag(field: InfoField) = tags[field]?.value
        song to TagEdit(
            title = tag(InfoField.Title), artist = tag(InfoField.Artist), album = tag(InfoField.Album), albumArtist = tag(InfoField.AlbumArtist),
            year = tag(InfoField.Year), track = tag(InfoField.Track), genre = tag(InfoField.Genre),
            artwork = cover?.jpeg, artworkWidth = cover?.width ?: 0, artworkHeight = cover?.height ?: 0,
        )
    }
}
