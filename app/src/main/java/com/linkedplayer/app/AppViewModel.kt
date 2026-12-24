package com.linkedplayer.app

import android.app.Application
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.linkedplayer.shared.songCount
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** A short pop-up message at the bottom of the screen, optionally with an action like Undo. */
class Snack(val message: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

private const val SYNC_DELAY_MS = 30_000L
/** Plays and History alone wait longer: a sync after every song used the connection the music needs. */
private const val PLAYS_SYNC_DELAY_MS = 15 * 60_000L

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = LibraryStore(app)
    private val main = Handler(Looper.getMainLooper())
    val lastFm = LastFmState(this)
    val server = ServerState(this)
    val watch = WatchSettings(this)
    val loudness = LoudnessScan(this)
    internal val player = PlayerUi()

    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    var songsLoaded by mutableStateOf(false)
        private set
    var albums by mutableStateOf<List<Album>>(emptyList())
        private set
    var artists by mutableStateOf<List<Artist>>(emptyList())
        private set

    /** Play counts by song id. */
    var playStats by mutableStateOf<Map<Long, PlayStat>>(PlayStats.load(app))
        private set

    private val settings = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    var songSort by mutableStateOf(
        SongSort.entries.firstOrNull { it.name == settings.getString("songSort", null) } ?: SongSort.Artist
    )
        private set

    var savingTags by mutableStateOf(false)
        private set

    var snack by mutableStateOf<Snack?>(null)
        private set

    /** Favorite song ids, newest first, and the same ids as a set for quick lookups. */
    var favorites by mutableStateOf(store.loadFavorites())
        private set
    var favoriteIds by mutableStateOf(favorites.toSet())
        private set

    var smartShuffle by mutableStateOf(settings.getBoolean("smartShuffle", true))
        private set
    var leveling by mutableStateOf(
        Leveling.entries.firstOrNull { it.name == settings.getString("leveling", null) } ?: Leveling.Off
    )
        private set

    /** Hide server songs that are also on the phone (see [Dedup]). */
    var hideStreamingCopies by mutableStateOf(settings.getBoolean("hideStreamingCopies", true))
        private set
    /** How many server songs are hidden as copies. */
    var hiddenCopies by mutableIntStateOf(0)
        private set

    fun changeSmartShuffle(enabled: Boolean) {
        smartShuffle = enabled
        settings.edit().putBoolean("smartShuffle", enabled).apply()
    }

    /** Takes effect from the next song (the player reads it when a song starts). */
    fun changeLeveling(mode: Leveling) {
        leveling = mode
        settings.edit().putString("leveling", mode.name).apply()
    }

    init {
        WearBridge.onFavoritesChanged = { reloadFavorites() }
        PlayStats.onChange = {
            val fresh = PlayStats.load(app)
            main.post { playStats = fresh }
        }
        // Server sync follows changes: a little later, so several quick edits go in one sync.
        ServerSync.load(app)
        LibraryData.onChanged = { main.post { syncWithServer(SYNC_DELAY_MS) } }
        PlayStats.onPlayRecorded = { main.post { syncWithServer(PLAYS_SYNC_DELAY_MS) } }
        PlayHistory.onCleared = { syncWithServer(SYNC_DELAY_MS) }
    }

    /** Loads run one after another, so an older one can't come in after a newer one. */
    private val loader = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "library") }

    // ---- Server sync (see ServerSync) ----

    private val syncRunnable = Runnable { syncDueAt = 0L; syncWithServer() }
    private var syncDueAt = 0L

    /**
     * Syncs favorites, playlists, links, plays and History with the server, now or after [delayMs].
     * A sync already due sooner is kept (so a play doesn't push back a library change). Main thread.
     */
    fun syncWithServer(delayMs: Long = 0) {
        val ctx = getApplication<Application>()
        if (delayMs > 0) {
            val due = System.currentTimeMillis() + delayMs
            if (syncDueAt in 1..due) return
            main.removeCallbacks(syncRunnable)
            if (!songsLoaded || RemoteLibrary.config(ctx) == null || !ServerSync.enabled(ctx)) return
            syncDueAt = due
            main.postDelayed(syncRunnable, delayMs)
            return
        }
        main.removeCallbacks(syncRunnable)
        syncDueAt = 0L
        if (!songsLoaded || RemoteLibrary.config(ctx) == null || !ServerSync.enabled(ctx)) return
        if (ServerSync.syncing) {
            main.postDelayed(syncRunnable, 5_000)
            return
        }
        PlayHistory.load(ctx)
        val local = ServerSync.Local(SyncIds(ctx, songs, albums), PlayHistory.entries, PlayHistory.clearedAt)
        ServerSync.sync(ctx, local) { applied ->
            com.linkedplayer.shared.DebugLog.info("sync", "From other devices: " + listOfNotNull(
                "library changes".takeIf { applied.libraryChanged },
                "${applied.newPlays} plays".takeIf { applied.newPlays > 0 },
                "History".takeIf { applied.history != null },
            ).ifEmpty { listOf("nothing new") }.joinToString(", "))
            if (applied.libraryChanged) reloadLibraryData()
            applied.history?.let { synced ->
                // Songs played while the sync was running aren't in its result yet.
                val since = PlayHistory.entries.filter { e -> e !in local.history }
                PlayHistory.replaceFromSync(ctx, (synced + since).filter { it.at > PlayHistory.clearedAt }, applied.historyClearedAt)
            }
        }
    }

    /** Syncs when the app comes back, if the last sync was a while ago. */
    fun syncIfStale() {
        if (System.currentTimeMillis() - ServerSync.lastSynced > 60_000) syncWithServer()
    }

    fun changeServerSync(on: Boolean) {
        ServerSync.setEnabled(getApplication(), on)
        if (on) syncWithServer()
    }

    /** Picks up library data changed underneath the screens (by server sync). */
    private fun reloadLibraryData() {
        reloadFavorites()
        favoriteAlbumIds = store.loadFavoriteAlbums()
        favoriteArtistKeys = store.loadFavoriteArtists()
        groups = store.loadGroups()
        playlists = store.loadPlaylists()
        refreshGroupColors()
    }

    // ---- Smart playlists ----

    fun mostPlayed(): List<Song> = songs.filter { (playStats[it.id]?.count ?: 0) > 0 }
        .sortedByDescending { playStats[it.id]?.count ?: 0 }.take(100)

    fun recentlyPlayed(): List<Song> = songs.filter { (playStats[it.id]?.lastPlayed ?: 0L) > 0L }
        .sortedByDescending { playStats[it.id]?.lastPlayed ?: 0L }.take(100)

    fun neverPlayed(): List<Song> = Sorting.sortSongs(songs.filter { (playStats[it.id]?.count ?: 0) == 0 }, SongSort.Artist)

    fun recentlyAdded(): List<Song> = songs.sortedByDescending { it.dateAdded }.take(100)

    fun playCount(song: Song): Int = playStats[song.id]?.count ?: 0

    // ---- Radio ----

    /**
     * Plays a radio built from [seed]: songs like it from your server (Navidrome's similar-songs
     * lookup), or, if that has nothing (phone-only song, no connection), songs by the same artist
     * and in the same genre. Linked groups are always added whole and in order.
     */
    fun startRadio(controller: androidx.media3.session.MediaController?, seed: Song) {
        val ctx = getApplication<Application>()
        showSnack("Starting radio from \"${seed.title}\"…")
        thread {
            val serverId = if (RemoteLibrary.isRemote(seed.id)) RemoteLibrary.track(ctx, seed.id)?.serverId
            else Dedup.serverCopyOf(seed.id)?.let { RemoteLibrary.track(ctx, it)?.serverId }
            val similar = serverId?.let { runCatching { RemoteLibrary.similarSongs(ctx, it) }.getOrNull() }.orEmpty()
            main.post {
                val byId = songs.associateBy { it.id }
                // A server song may be shown as its phone copy.
                val found = similar.mapNotNull { id -> byId[id] ?: Dedup.phoneCopy[id]?.let { byId[it] } }.distinct()
                val picks = if (found.size >= 5) found else localRadio(seed)
                val out = LinkedHashSet<Song>()
                withGroup(seed).forEach { out += it }
                picks.forEach { s -> if (s.id != seed.id) withGroup(s).forEach { out += it } }
                if (out.size <= 1) {
                    showSnack("Not enough similar music for a radio from this song")
                    return@post
                }
                controller?.playList(out.toList())
                showSnack(if (found.size >= 5) "Radio: songs like \"${seed.title}\"" else "Radio: more from ${seed.artist} and similar")
            }
        }
    }

    /** Radio without the server: the same artist and genre, spread out by smart shuffle. */
    private fun localRadio(seed: Song): List<Song> {
        val artistKey = Sorting.nameKey(seed.libraryArtist)
        val pool = songs.filter { s ->
            s.id != seed.id && (Sorting.nameKey(s.libraryArtist) == artistKey || (seed.genre.isNotBlank() && s.genre.equals(seed.genre, ignoreCase = true)))
        }
        return LinkedShuffle.shuffle(pool, groups, spreadArtists = true).take(60)
    }

    fun withGroup(song: Song, playlist: Playlist? = null): List<Song> {
        val group = (groupsFor(playlist?.id) + groups).firstOrNull { song.id in it.songIds } ?: return listOf(song)
        return songsFor(group.songIds)
    }

    /** Several songs to queue, each with its whole linked group (a playlist's own links first). */
    fun withGroups(songs: List<Song>, playlistId: String? = null): List<Song> {
        val all = (groupsFor(playlistId) + groups).map { it.songIds }
        return songsFor(com.linkedplayer.shared.LinkedStart.withGroups(songs.map { it.id }, all))
    }

    fun toggleFavorite(song: Song) = setFavorite(listOf(song), song.id !in favoriteIds)

    /** Favorites or unfavorites several songs at once (with Undo). */
    fun setFavorite(songs: List<Song>, favorite: Boolean) {
        val changed = songs.filter { (it.id in favoriteIds) != favorite }
        if (changed.isEmpty()) return
        val before = favorites
        val ids = changed.map { it.id }.toSet()
        if (!favorite) HandRemovals.note(getApplication(), com.linkedplayer.shared.SyncData.FAVORITES_LIST, ids)
        replaceFavorites(if (favorite) changed.map { it.id } + before.filterNot { it in ids } else before.filterNot { it in ids })
        val what = if (changed.size == 1) "" else songCount(changed.size) + " "
        showSnack(if (favorite) "Added ${what}to Favorite Songs" else "Removed ${what}from Favorite Songs", "Undo") {
            replaceFavorites(before)
            changed.forEach { loveLater(it, !favorite) }
        }
        changed.forEach { loveLater(it, favorite) }
    }

    /** Favorite Songs is shown as a playlist: drag to reorder it. */
    fun moveFavorite(fromId: Long, toId: Long) {
        val list = favorites.toMutableList()
        val from = list.indexOf(fromId)
        val to = list.indexOf(toId)
        if (from < 0 || to < 0 || from == to) return
        list.add(to, list.removeAt(from))
        replaceFavorites(list)
    }

    /** A favorite changed from the watch. */
    private fun reloadFavorites() {
        val ids = store.loadFavorites()
        favorites = ids
        favoriteIds = ids.toSet()
    }

    internal fun replaceFavorites(ids: List<Long>) {
        favorites = ids
        favoriteIds = ids.toSet()
        store.saveFavorites(ids)
    }

    private fun loveLater(song: Song, loved: Boolean) = LastFm.loveIfWanted(getApplication(), song, loved)

    fun showSnack(message: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        snack = Snack(message, actionLabel, action)
    }

    fun clearSnack(shown: Snack) {
        if (snack === shown) snack = null
    }

    var themeMode by mutableStateOf(
        ThemeMode.entries.firstOrNull { it.name == settings.getString("theme", null) } ?: ThemeMode.System
    )
        private set
    var artColorsEnabled by mutableStateOf(settings.getBoolean("artColors", true))
        private set

    fun changeTheme(mode: ThemeMode) {
        themeMode = mode
        settings.edit().putString("theme", mode.name).apply()
    }

    var flagMissingInfo by mutableStateOf(settings.getBoolean("flagMissing", true))
        private set

    fun changeFlagMissingInfo(enabled: Boolean) {
        flagMissingInfo = enabled
        settings.edit().putBoolean("flagMissing", enabled).apply()
    }

    /** True when some songs come from the music server, so "where is it" labels are worth showing. */
    /** Any server songs in the library (set when the library loads; it used to scan every song on each redraw). */
    var hasStreaming by mutableStateOf(false)
        private set

    fun changeArtColors(enabled: Boolean) {
        artColorsEnabled = enabled
        settings.edit().putBoolean("artColors", enabled).apply()
    }
    private var groupsState by mutableStateOf(store.loadGroups().also { LinkedStart.libraryGroups = it.map { g -> g.songIds } })
    /** Library-wide links (also handed to [LinkedStart], so tapping a linked song plays its group from the top). */
    var groups: List<LinkGroup>
        get() = groupsState
        private set(value) {
            groupsState = value
            LinkedStart.libraryGroups = value.map { it.songIds }
        }
    var playlists by mutableStateOf(store.loadPlaylists())
        private set

    init {
        // Images of playlists deleted in an earlier session (kept until now so Undo could restore them).
        val keep = playlists.map { it.id }.toSet()
        thread { PlaylistArt.removeUnused(app, keep) }
    }

    /** Group id -> bar color taken from its album art. Groups without usable art aren't in here. */
    var groupArtColors by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private val colorWorker = Executors.newSingleThreadExecutor()
    private val artColorCache = HashMap<String, Int?>() // key: the group's song ids, in order

    /** Loads the library. [thenSync]: sync with the server afterwards (it always does on the first load). */
    fun loadSongs(thenSync: Boolean = false) {
        val ctx = getApplication<Application>()
        loader.execute {
            val started = System.currentTimeMillis()
            val local = MusicRepository.loadSongs(ctx)
            val remote = RemoteLibrary.songs(ctx)
            val (loaded, hidden) = if (hideStreamingCopies) Dedup.merge(local, remote) else (local + remote) to 0
            val loadedAlbums = Sorting.albums(loaded)
            val loadedArtists = Sorting.artists(loadedAlbums)
            Downloads.load(ctx)
            com.linkedplayer.shared.DebugLog.info("library", "Loaded ${local.size} phone songs and ${remote.size} server songs ($hidden server copies hidden) in ${System.currentTimeMillis() - started} ms")
            // Which phone files are compressed while the server has them lossless (BetterCopy).
            thread(priority = Thread.MIN_PRIORITY) { BetterCopy.scan(ctx, local) }
            main.post {
                refreshDownloads()
                hiddenCopies = hidden
                songs = loaded
                albums = loadedAlbums
                artists = loadedArtists
                hasStreaming = loaded.any { RemoteLibrary.isRemote(it.id) }
                val firstLoad = !songsLoaded
                songsLoaded = true
                adoptPhoneCopies()
                refreshGroupColors()
                if (firstLoad || thenSync) syncWithServer()
            }
        }
    }

    fun changeHideStreamingCopies(enabled: Boolean) {
        hideStreamingCopies = enabled
        settings.edit().putBoolean("hideStreamingCopies", enabled).apply()
        loadSongs()
    }

    fun changeSongSort(sort: SongSort) {
        songSort = sort
        settings.edit().putString("songSort", sort.name).apply()
    }

    var albumSort by mutableStateOf(
        AlbumSort.entries.firstOrNull { it.name == settings.getString("albumSort", null) } ?: AlbumSort.Artist
    )
        private set

    fun changeAlbumSort(sort: AlbumSort) {
        albumSort = sort
        settings.edit().putString("albumSort", sort.name).apply()
    }

    /**
     * Writes tag edits into the files (Android must already have allowed it),
     * then asks Android to re-read them and reloads the library.
     */
    fun saveTags(edits: List<Pair<Song, TagEdit>>) {
        if (edits.isEmpty() || savingTags) return
        val ctx = getApplication<Application>()
        savingTags = true
        thread {
            var failed = 0
            var lastError: String? = null
            for ((song, edit) in edits) {
                try {
                    TagWriter.write(ctx, song, edit)
                } catch (e: Exception) {
                    failed++
                    lastError = e.message
                }
            }
            val message = when {
                failed == 0 && edits.size == 1 -> "Saved"
                failed == 0 -> "Saved ${songCount(edits.size)}"
                else -> "Couldn't save $failed of ${edits.size}" + (lastError?.let { ": $it" } ?: "")
            }
            val paths = edits.mapNotNull { it.first.path }.toTypedArray()
            val finish = Runnable {
                savingTags = false
                showSnack(message)
                colorWorker.execute { artColorCache.clear() }
                if (edits.any { it.second.artwork != null }) { ArtCache.clear(); ArtProvider.clear(getApplication()) }
                loadSongs()
            }
            if (paths.isEmpty()) {
                main.postDelayed(finish, 1000)
            } else {
                var remaining = paths.size
                MediaScannerConnection.scanFile(ctx, paths, null) { _, _ ->
                    main.post {
                        remaining--
                        if (remaining == 0) finish.run()
                    }
                }
            }
        }
    }

    // Song id -> song, rebuilt when the library changes.
    private var byIdOf: List<Song>? = null
    private var byIdMap: Map<Long, Song> = emptyMap()

    /** The library song with [id] (or its phone copy, for a hidden server copy). Main thread. */
    fun songById(id: Long): Song? {
        val current = songs
        if (byIdOf !== current) {
            byIdMap = current.associateBy { it.id }
            byIdOf = current
        }
        return byIdMap[id] ?: byIdMap[Dedup.canonical(id)]
    }

    /** By name, whatever its capitals or a leading "The". */
    fun findArtist(name: String): Artist? = Sorting.nameKey(name).let { key -> artists.firstOrNull { Sorting.nameKey(it.name) == key } }

    fun albumById(id: String): Album? = id.toLongOrNull()?.let { wanted -> albums.firstOrNull { it.id == wanted } }

    fun playlistById(id: String): Playlist? = playlists.firstOrNull { it.id == id }

    fun songsFor(ids: List<Long>): List<Song> = ids.mapNotNull(::songById).distinctBy { it.id }

    /**
     * Favorites, links and playlists saved under a server song's id now point at its phone copy
     * once the song is also on the phone (the server copy is hidden as a duplicate). Without this
     * the song quietly dropped out of those lists.
     */
    private fun adoptPhoneCopies() {
        if (Dedup.phoneCopy.isEmpty()) return
        fun fix(ids: List<Long>) = ids.map(Dedup::canonical).distinct()
        val f = fix(favorites)
        if (f != favorites) replaceFavorites(f)
        val g = groups.map { it.copy(songIds = fix(it.songIds)) }
        if (g != groups) updateGroups(g)
        val p = playlists.map { pl -> pl.copy(songIds = fix(pl.songIds), groups = pl.groups.map { it.copy(songIds = fix(it.songIds)) }) }
        if (p != playlists) updatePlaylists(p)
    }

    /** Shuffles keeping linked songs together; [smart] also spreads artists out. Remembers the choice. */
    /**
     * Shuffles keeping linked songs together; [smart] also spreads artists out. Remembers the choice.
     * In a [playlist], its own links come first, then library-wide links for the other songs.
     */
    fun linkedShuffle(list: List<Song>, smart: Boolean = smartShuffle, playlist: Playlist? = null): List<Song> {
        if (smart != smartShuffle) changeSmartShuffle(smart)
        // Smart Shuffle leans towards songs and artists you haven't heard in a while.
        val stats = playStats
        return LinkedShuffle.shuffle(
            list, shuffleGroups(playlist?.id), spreadArtists = smart,
            lastPlayedSec = { s -> stats[s.id]?.lastPlayed ?: stats[Dedup.canonical(s.id)]?.lastPlayed ?: 0L },
        )
    }

    /** The links that apply when shuffling: a playlist's own links first (they win), then library-wide ones. */
    fun shuffleGroups(playlistId: String?): List<LinkGroup> =
        (playlistId?.let { id -> playlists.firstOrNull { it.id == id }?.groups } ?: emptyList()) + groups

    // ---- Link groups ----
    // [playlistId] null = library-wide links; otherwise links that only apply inside that playlist.

    fun groupsFor(playlistId: String?): List<LinkGroup> =
        if (playlistId == null) groups else playlists.firstOrNull { it.id == playlistId }?.groups ?: emptyList()

    private fun setGroupsFor(playlistId: String?, newGroups: List<LinkGroup>) {
        if (playlistId == null) updateGroups(newGroups)
        else updatePlaylists(playlists.map { if (it.id == playlistId) it.copy(groups = newGroups) else it })
    }

    /** Links songs in the given order. A song can only be in one group (per playlist), so it's removed from any other. */
    fun link(ids: List<Long>, playlistId: String? = null) {
        val unique = ids.distinct()
        if (unique.size < 2) return
        val idSet = unique.toSet()
        val before = groupsFor(playlistId)
        val cleaned = before
            .map { it.copy(songIds = it.songIds.filterNot { id -> id in idSet }) }
            .filter { it.songIds.size >= 2 }
        setGroupsFor(playlistId, cleaned + LinkGroup(LibraryStore.newId(), unique))
        com.linkedplayer.shared.DebugLog.info("library", "Linked ${unique.size} songs" + if (playlistId == null) " (everywhere)" else " in playlist \"${playlists.firstOrNull { it.id == playlistId }?.name}\"")
        val where = if (playlistId == null) "" else " in this playlist"
        showSnack("Linked ${unique.size} songs$where", "Undo") { setGroupsFor(playlistId, before) }
    }

    /** Unlinks a group, with Undo. */
    fun unlinkGroup(groupId: String, playlistId: String? = null) {
        val before = groupsFor(playlistId)
        if (before.none { it.id == groupId }) return
        setGroupsFor(playlistId, before.filterNot { it.id == groupId })
        com.linkedplayer.shared.DebugLog.info("library", "Unlinked a group of ${before.firstOrNull { it.id == groupId }?.songIds?.size} songs" + if (playlistId == null) "" else " (in a playlist)")
        showSnack("Songs unlinked", "Undo") { setGroupsFor(playlistId, before) }
    }

    /** How many linked groups there are: library-wide plus every playlist's own. */
    val linkedGroupCount: Int get() = groups.size + playlists.sumOf { it.groups.size }

    /**
     * Removes every link, library-wide and in every playlist (the songs stay where they are).
     * Server sync passes it on, so the other devices lose them too. Undo puts them all back.
     */
    fun unlinkAll() {
        val beforeGroups = groups
        val beforePlaylists = playlists
        val n = linkedGroupCount
        if (n == 0) return
        com.linkedplayer.shared.DebugLog.info("library", "Unlink All: removed $n linked groups")
        updateGroups(emptyList())
        updatePlaylists(playlists.map { if (it.groups.isEmpty()) it else it.copy(groups = emptyList()) })
        showSnack(if (n == 1) "1 linked group removed" else "$n linked groups removed", "Undo") {
            updateGroups(beforeGroups)
            updatePlaylists(playlists.map { p -> beforePlaylists.firstOrNull { it.id == p.id }?.let { p.copy(groups = it.groups) } ?: p })
        }
    }

    fun deleteGroup(groupId: String) = updateGroups(groups.filterNot { it.id == groupId })

    /** Custom bar color for a group (ARGB), or null for automatic. */
    fun setGroupColor(groupId: String, color: Int?, playlistId: String? = null) {
        setGroupsFor(playlistId, groupsFor(playlistId).map { if (it.id == groupId) it.copy(color = color) else it })
    }

    /** Names a linked group by hand; null or blank goes back to the automatic name (from its songs). */
    fun renameGroup(groupId: String, name: String?, playlistId: String? = null) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        com.linkedplayer.shared.DebugLog.info("library", "Renamed a linked group to ${clean?.let { "\"$it\"" } ?: "its automatic name"}")
        setGroupsFor(playlistId, groupsFor(playlistId).map { if (it.id == groupId) it.copy(name = clean) else it })
    }

    fun moveInGroup(groupId: String, index: Int, delta: Int, playlistId: String? = null) {
        setGroupsFor(playlistId, groupsFor(playlistId).map { g ->
            if (g.id != groupId) return@map g
            val target = index + delta
            if (target !in g.songIds.indices) return@map g
            val list = g.songIds.toMutableList()
            val tmp = list[index]
            list[index] = list[target]
            list[target] = tmp
            g.copy(songIds = list)
        })
    }

    // ---- Favorite albums and artists ----

    var favoriteAlbumIds by mutableStateOf(store.loadFavoriteAlbums())
        private set
    var favoriteArtistKeys by mutableStateOf(store.loadFavoriteArtists())
        private set

    fun isFavorite(album: Album) = album.id in favoriteAlbumIds
    fun isFavorite(artist: Artist) = Sorting.nameKey(artist.name) in favoriteArtistKeys

    fun toggleFavorite(album: Album) {
        val on = album.id !in favoriteAlbumIds
        favoriteAlbumIds = if (on) favoriteAlbumIds + album.id else favoriteAlbumIds - album.id
        store.saveFavoriteAlbums(favoriteAlbumIds)
        showSnack(if (on) "Added \"${album.title}\" to favorites" else "Removed \"${album.title}\" from favorites")
    }

    fun toggleFavorite(artist: Artist) {
        val key = Sorting.nameKey(artist.name)
        val on = key !in favoriteArtistKeys
        favoriteArtistKeys = if (on) favoriteArtistKeys + key else favoriteArtistKeys - key
        store.saveFavoriteArtists(favoriteArtistKeys)
        showSnack(if (on) "Added ${artist.name} to favorites" else "Removed ${artist.name} from favorites")
    }

    // ---- Downloads (server songs to the phone) ----

    var downloadStates by mutableStateOf<Map<Long, Downloads.State>>(emptyMap())
        private set
    private var watchingDownloads = false

    private fun refreshDownloads() {
        val ctx = getApplication<Application>()
        Downloads.refresh(ctx)
        downloadStates = Downloads.states
        // Keep checking every 2 s while anything is downloading.
        if (Downloads.pendingCount > 0 && !watchingDownloads) {
            watchingDownloads = true
            main.postDelayed({
                watchingDownloads = false
                refreshDownloads()
            }, 2000)
        }
    }

    /** Songs waiting for the user to pick a download quality; shows the quality dialog. */
    var downloadRequest by mutableStateOf<List<Song>?>(null)
        private set

    /** The quality to always download in, or null to ask each time. */
    var downloadQuality by mutableStateOf(
        StreamQuality.entries.firstOrNull { it.name == settings.getString("downloadQuality", null) }
    )
        private set

    fun changeDownloadQuality(quality: StreamQuality?) {
        downloadQuality = quality
        settings.edit().putString("downloadQuality", quality?.name).apply()
    }

    fun download(songs: List<Song>) {
        val todo = songs.filter {
            RemoteLibrary.isRemote(it.id) && Downloads.state(it.id).let { s -> s != Downloads.State.Done && s != Downloads.State.Pending }
        }
        if (todo.isEmpty()) {
            showSnack("Already downloaded")
            return
        }
        val q = downloadQuality
        if (q == null) downloadRequest = todo else startDownload(todo, q)
    }

    fun cancelDownloadRequest() {
        downloadRequest = null
    }

    fun startDownload(songs: List<Song>, quality: StreamQuality, rememberChoice: Boolean = false) {
        downloadRequest = null
        if (rememberChoice) changeDownloadQuality(quality)
        val ctx = getApplication<Application>()
        val multiDisc = albums.filter { a -> a.songs.map { it.disc }.distinct().size > 1 }.map { it.id }.toSet()
        val n = Downloads.download(ctx, songs, multiDisc, quality)
        refreshDownloads()
        showSnack(if (n == 0) "Already downloaded" else "Downloading ${songCount(n)}")
    }

    fun removeDownloads(songs: List<Song>) {
        val ctx = getApplication<Application>()
        Downloads.remove(ctx, songs.map { it.id })
        refreshDownloads()
        showSnack(
            if (songs.size == 1) "Download removed. The song still streams from your server."
            else "Downloads removed. The songs still stream from your server."
        )
    }

    fun removeAllDownloads() {
        Downloads.removeAll(getApplication())
        refreshDownloads()
        showSnack("All downloads removed")
    }

    fun isDownloaded(song: Song) = downloadStates[song.id] == Downloads.State.Done

    private fun updateGroups(newGroups: List<LinkGroup>) {
        groups = newGroups
        store.saveGroups(newGroups)
        refreshGroupColors()
    }

    /** Works out each group's album-art color in the background. */
    private fun refreshGroupColors() {
        if (!songsLoaded) return
        val ctx = getApplication<Application>()
        val snapshot = groups + playlists.flatMap { it.groups }
        colorWorker.execute {
            val result = HashMap<String, Int>()
            for (g in snapshot) {
                val key = g.songIds.joinToString(",")
                val color = if (artColorCache.containsKey(key)) artColorCache[key]
                else ArtColors.colorFor(ctx, g.songIds).also { artColorCache[key] = it }
                if (color != null) result[g.id] = color
            }
            main.post { groupArtColors = result }
        }
    }

    override fun onCleared() {
        PlayStats.onChange = null
        PlayStats.onPlayRecorded = null
        LibraryData.onChanged = null
        PlayHistory.onCleared = null
        main.removeCallbacks(syncRunnable)
        colorWorker.shutdownNow()
        WearBridge.onFavoritesChanged = null
    }

    // ---- Playlists ----

    fun createPlaylist(name: String, songIds: List<Long> = emptyList()): String {
        val p = Playlist(LibraryStore.newId(), name.trim().ifBlank { "New playlist" }, songIds.distinct())
        updatePlaylists(playlists + p)
        com.linkedplayer.shared.DebugLog.info("library", "Created playlist \"${p.name}\" with ${p.songIds.size} songs")
        showSnack("Created ${p.name}")
        return p.id
    }

    fun deletePlaylist(id: String) {
        val before = playlists
        val name = before.firstOrNull { it.id == id }?.name ?: return
        updatePlaylists(before.filterNot { it.id == id })
        com.linkedplayer.shared.DebugLog.info("library", "Deleted playlist \"$name\"")
        showSnack("Deleted \"$name\"", "Undo") { updatePlaylists(before) }
    }

    fun addToPlaylist(playlistId: String, ids: List<Long>) {
        playlists.firstOrNull { it.id == playlistId }?.let { p ->
            showSnack(if (ids.size == 1) "Added to ${p.name}" else "Added ${ids.size} songs to ${p.name}")
        }
        updatePlaylists(playlists.map { p ->
            if (p.id == playlistId) p.copy(songIds = (p.songIds + ids).distinct()) else p
        })
    }

    /** A Library page to open from outside the Library tab (e.g. Now Playing → album). */
    var libraryRequest by mutableStateOf<String?>(null)
        private set

    fun openInLibrary(route: String) {
        libraryRequest = route
    }

    fun libraryRequestHandled() {
        libraryRequest = null
    }

    // Song id -> album id, rebuilt when the albums change (for "Go to album").
    private var albumIndexOf: List<Album>? = null
    private var albumIndex: Map<Long, Long> = emptyMap()

    /** The album [songId] is on, if any. Main thread. */
    fun albumIdFor(songId: Long): Long? {
        val current = albums
        if (albumIndexOf !== current) {
            albumIndex = current.flatMap { a -> a.songs.map { it.id to a.id } }.toMap()
            albumIndexOf = current
        }
        return albumIndex[songId]
    }

    /** Playlists for lists: favorites first, otherwise in the order they were made. */
    val sortedPlaylists: List<Playlist>
        get() = playlists.filter { it.favorite } + playlists.filterNot { it.favorite }

    fun toggleFavorite(playlist: Playlist) {
        val on = !playlist.favorite
        updatePlaylists(playlists.map { if (it.id == playlist.id) it.copy(favorite = on) else it })
        showSnack(if (on) "Added \"${playlist.name}\" to favorites" else "Removed \"${playlist.name}\" from favorites")
    }

    /**
     * Saves a playlist's name, description and image. [newArt] is a new JPEG image; [removeArt]
     * goes back to the first song's artwork.
     */
    fun editPlaylist(id: String, name: String, description: String, newArt: ByteArray?, removeArt: Boolean) {
        val ctx = getApplication<Application>()
        val p = playlists.firstOrNull { it.id == id } ?: return
        var artVersion = p.artVersion
        if (newArt != null) {
            if (PlaylistArt.save(ctx, id, newArt)) artVersion = System.currentTimeMillis()
            else showSnack("Couldn't save the image")
        } else if (removeArt) {
            PlaylistArt.delete(ctx, id)
            artVersion = 0L
        }
        updatePlaylists(playlists.map {
            if (it.id == id) it.copy(
                name = name.trim().ifBlank { p.name },
                description = description.trim(),
                artVersion = artVersion,
            ) else it
        })
    }

    /** Which linked group each song is in, inside [playlist] (its own links win over library-wide ones). */
    fun playlistGroupOf(playlist: Playlist): (Long) -> String? {
        val map = HashMap<Long, String>()
        groups.forEach { g -> g.songIds.forEach { map[it] = g.id } }
        playlist.groups.forEach { g -> g.songIds.forEach { map[it] = g.id } }
        return { map[it] }
    }

    /**
     * Drag to reorder in a playlist: moves [songId] past [targetId]. Linked songs sitting together
     * move as one block, and other linked groups are jumped over whole, so links never get split.
     */
    fun movePlaylistSong(playlistId: String, songId: Long, targetId: Long) {
        updatePlaylists(playlists.map { p ->
            if (p.id != playlistId) return@map p
            val moved = LinkedMove.move(p.songIds, songId, targetId, playlistGroupOf(p))
            if (moved == p.songIds) p else p.copy(songIds = moved)
        })
    }

    fun removeFromPlaylist(playlistId: String, songId: Long) = removeFromPlaylist(playlistId, listOf(songId))

    fun removeFromPlaylist(playlistId: String, songIds: Collection<Long>) {
        val before = playlists
        val ids = songIds.toSet()
        HandRemovals.note(getApplication(), playlistId, ids)
        com.linkedplayer.shared.DebugLog.info("library", "Removed ${ids.size} songs from playlist \"${before.firstOrNull { it.id == playlistId }?.name}\"")
        showSnack(if (ids.size == 1) "Removed from playlist" else "Removed ${ids.size} songs from playlist", "Undo") {
            updatePlaylists(before)
        }
        updatePlaylists(playlists.map { p ->
            if (p.id == playlistId) p.copy(songIds = p.songIds.filterNot { it in ids }) else p
        })
    }

    /** Puts [newId] where [oldId] was in a playlist (a song that can't be found, swapped for the library's copy). */
    fun replaceInPlaylist(playlistId: String, oldId: Long, newId: Long) {
        val before = playlists
        com.linkedplayer.shared.DebugLog.info("library", "Replaced a missing song in playlist \"${before.firstOrNull { it.id == playlistId }?.name}\"")
        showSnack("Replaced", "Undo") { updatePlaylists(before) }
        updatePlaylists(playlists.map { p ->
            if (p.id != playlistId) p else p.copy(
                songIds = p.songIds.map { if (it == oldId) newId else it }.distinct(),
                groups = p.groups.map { g -> g.copy(songIds = g.songIds.map { if (it == oldId) newId else it }.distinct()) },
            )
        })
    }

    private fun updatePlaylists(newPlaylists: List<Playlist>) {
        playlists = newPlaylists
        store.savePlaylists(newPlaylists)
        refreshGroupColors()
    }

}
