package com.linkedplayer.app.state

import android.app.Application
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.linkedplayer.app.ArtProvider
import com.linkedplayer.app.WearBridge
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.BetterCopy
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LinkedShuffle
import com.linkedplayer.app.library.MusicRepository
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.PlaylistArt
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.library.TagEdit
import com.linkedplayer.app.library.TagWriter
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.app.ui.parts.ArtCache
import com.linkedplayer.app.ui.playing.PlayerUi
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.LinkedStart
import com.linkedplayer.shared.songCount
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A short pop-up message at the bottom of the screen, optionally with an action like Undo. */
class Snack(val message: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

/** What the screens show: the music library itself, and (each in its own class) everything around it. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val main = Handler(Looper.getMainLooper())

    // ---- The library (declared before the parts below, which read it) ----

    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    var songsLoaded by mutableStateOf(false)
        private set
    var albums by mutableStateOf<List<Album>>(emptyList())
        private set
    var artists by mutableStateOf<List<Artist>>(emptyList())
        private set
    /** How many server songs are hidden, being on the phone too. */
    var hiddenCopies by mutableIntStateOf(0)
        private set
    /** Whether any song comes from the music server, so "where is it" labels are worth showing. */
    var hasStreaming by mutableStateOf(false)
        private set
    /** Play counts by song id. */
    var playStats by mutableStateOf(PlayStats.load(app))
        private set

    // ---- The parts ----

    val settings = AppSettings(app)
    internal val player = PlayerUi()
    val groupArt = GroupArt(this)
    val lists = UserLists(this)
    val downloads = DownloadsState(this)
    val server = ServerState(this)
    val sync = SyncState(this)
    val lastFm = LastFmState(this)
    val watch = WatchSettings(this)
    val loudness = LoudnessScan(this)

    init {
        WearBridge.onFavoritesChanged = { lists.reload() }
        PlayStats.onChange = { PlayStats.load(app).let { fresh -> onMain { playStats = fresh } } }
        // Images of playlists deleted in an earlier session (kept until now so Undo could restore them).
        val keep = lists.playlists.map { it.id }.toSet()
        thread { PlaylistArt.removeUnused(app, keep) }
    }

    override fun onCleared() {
        PlayStats.onChange = null
        WearBridge.onFavoritesChanged = null
        sync.close()
        groupArt.close()
    }

    // ---- Work in the background ----

    /** Does [work] off the main thread, then [then], back on it, with how it went. */
    internal fun <T> background(work: () -> T, then: (Result<T>) -> Unit = {}) {
        thread {
            val result = runCatching(work)
            onMain { then(result) }
        }
    }

    /** For work in the background: does [action] on the main thread, now or in [delayMs]. */
    internal fun onMain(delayMs: Long = 0, action: () -> Unit) { main.postDelayed(action, delayMs) }

    // ---- Messages and going places ----

    var snack by mutableStateOf<Snack?>(null)
        private set

    fun showSnack(message: String, actionLabel: String? = null, action: (() -> Unit)? = null) { snack = Snack(message, actionLabel, action) }

    fun clearSnack(shown: Snack) { if (snack === shown) snack = null }

    /** A Library page to open from outside the Library tab (e.g. Now Playing → album). */
    var libraryRequest by mutableStateOf<String?>(null)
        private set

    fun openInLibrary(route: String) { libraryRequest = route }

    fun libraryRequestHandled() { libraryRequest = null }

    // ---- Loading ----

    /** Loads run one after another, so an older one can't come in after a newer one. */
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "library") }

    private class Loaded(val songs: List<Song>, val hidden: Int) {
        val albums = Sorting.albums(songs)
        val artists = Sorting.artists(albums)
        val streaming = songs.any { RemoteLibrary.isRemote(it.id) }
    }

    /** Loads the library. [thenSync]: sync with the server afterwards (it always does on the first load). */
    fun loadSongs(thenSync: Boolean = false) {
        val app = getApplication<Application>()
        loader.execute {
            val started = System.currentTimeMillis()
            val library = MusicRepository.library(app)
            val loaded = Loaded(library.songs, library.hiddenCopies)
            Downloads.load(app)
            DebugLog.info("library", "Loaded ${library.phone.size} phone songs and ${library.server.size} server songs (${library.hiddenCopies} server copies hidden) in ${System.currentTimeMillis() - started} ms")
            // Which phone files are compressed while the server has them lossless (BetterCopy).
            thread(priority = Thread.MIN_PRIORITY) { BetterCopy.scan(app, library.phone) }
            onMain { show(loaded, thenSync) }
        }
    }

    private fun show(loaded: Loaded, thenSync: Boolean) {
        val first = !songsLoaded
        songs = loaded.songs
        albums = loaded.albums
        artists = loaded.artists
        hiddenCopies = loaded.hidden
        hasStreaming = loaded.streaming
        songsLoaded = true
        downloads.refresh()
        lists.adoptPhoneCopies()
        groupArt.refresh()
        if (first || thenSync) sync.start()
    }

    // ---- Finding things ----

    // Song id -> song, and song id -> album id, made again when the library changes.
    private val songIndex = Index({ songs }) { list -> list.associateBy { it.id } }
    private val albumIndex = Index({ albums }) { list -> list.flatMap { a -> a.songs.map { it.id to a.id } }.toMap() }

    /** The library song with [id] (or its phone copy, for a hidden server copy). Main thread. */
    fun songById(id: Long): Song? = songIndex.now.let { it[id] ?: it[Dedup.canonical(id)] }

    fun songsFor(ids: List<Long>): List<Song> = ids.mapNotNull(::songById).distinctBy { it.id }

    /** The album [songId] is on, if any. Main thread. */
    fun albumIdFor(songId: Long): Long? = albumIndex.now[songId]

    fun albumById(id: String): Album? = id.toLongOrNull()?.let { wanted -> albums.firstOrNull { it.id == wanted } }

    /** By name, whatever its capitals or a leading "The". */
    fun findArtist(name: String): Artist? = Sorting.nameKey(name).let { key -> artists.firstOrNull { Sorting.nameKey(it.name) == key } }

    fun playCount(song: Song): Int = playStats[song.id]?.count ?: 0

    // ---- Songs and their links ----

    /** [song] with its whole linked group, in order (in a [playlist], its own links count first). */
    fun withGroup(song: Song, playlist: Playlist? = null): List<Song> =
        lists.allGroups(playlist?.id).firstOrNull { song.id in it.songIds }?.let { songsFor(it.songIds) } ?: listOf(song)

    /** Several songs to queue, each with its whole linked group (a playlist's own links first). */
    fun withGroups(songs: List<Song>, playlistId: String? = null): List<Song> =
        songsFor(LinkedStart.withGroups(songs.map { it.id }, lists.allGroups(playlistId).map { it.songIds }))

    /**
     * Shuffles keeping linked songs together; [smart] also spreads artists out, and leans towards songs
     * and artists you haven't heard in a while. Remembers the choice. In a [playlist], its own links
     * come first, then library-wide links for the other songs.
     */
    fun linkedShuffle(list: List<Song>, smart: Boolean = settings.smartShuffle, playlist: Playlist? = null): List<Song> {
        if (smart != settings.smartShuffle) settings.smartShuffle = smart
        return LinkedShuffle.shuffle(list, lists.allGroups(playlist?.id), smart, playStats)
    }

    // ---- Editing tags ----

    var savingTags by mutableStateOf(false)
        private set

    /**
     * Writes tag edits into the files (Android must already have allowed it),
     * then asks Android to re-read them and reloads the library.
     */
    fun saveTags(edits: List<Pair<Song, TagEdit>>) {
        if (edits.isEmpty() || savingTags) return
        savingTags = true
        val app = getApplication<Application>()
        thread {
            val errors = edits.mapNotNull { (song, edit) -> runCatching { TagWriter.write(app, song, edit) }.exceptionOrNull() }
            val message = when {
                errors.isNotEmpty() -> "Couldn't save ${errors.size} of ${edits.size}" + (errors.last().message?.let { ": $it" } ?: "")
                edits.size == 1 -> "Saved"
                else -> "Saved ${songCount(edits.size)}"
            }
            fun finish() {
                savingTags = false
                showSnack(message)
                groupArt.forget()
                if (edits.any { it.second.artwork != null }) { ArtCache.clear(); ArtProvider.clear(app) }
                loadSongs()
            }
            val paths = edits.mapNotNull { it.first.path }
            if (paths.isEmpty()) onMain(1000) { finish() }
            else {
                val left = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(app, paths.toTypedArray(), null) { _, _ -> if (left.decrementAndGet() == 0) onMain { finish() } }
            }
        }
    }
}

/** Something looked up often, worked out from [source] again only when that changes. */
private class Index<S, T>(private val source: () -> S, private val make: (S) -> T) {
    private var from: S? = null
    private var made: T? = null
    val now: T
        get() {
            val current = source()
            made?.takeIf { from === current }?.let { return it }
            return make(current).also { made = it; from = current }
        }
}
