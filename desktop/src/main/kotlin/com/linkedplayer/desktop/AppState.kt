package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.linkedplayer.shared.linkedShuffleIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID

/** The app's own background work, on the window's thread unless it says otherwise. */
val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

enum class SongSort(val label: String) { Title("Title"), Artist("Artist"), Recent("Recently Added") }
enum class AlbumSort(val label: String) { Artist("Artist"), Newest("Year (Newest)"), Oldest("Year (Oldest)"), Recent("Recently Added") }
enum class ThemeMode(val label: String) { System("Match Windows"), Light("Light"), Dark("Dark") }

/** The accent colors (the same choices as the phone apps). */
enum class AccentChoice(val label: String, val color: Color) {
    Red("Red", Color(0xFFFF3B30)), Pink("Pink", Color(0xFFFF2D55)), Orange("Orange", Color(0xFFFF9500)),
    Green("Green", Color(0xFF34C759)), Teal("Teal", Color(0xFF30B0C7)), Blue("Blue", Color(0xFF007AFF)),
    Indigo("Indigo", Color(0xFF5856D6)), Purple("Purple", Color(0xFFAF52DE)),
}

/**
 * The app's state, like the phones' view models: the library (server + this PC's folders, server
 * copies of PC songs hidden), favorites, links, playlists, plays and History (kept the same on
 * every device through server sync), and settings. Everything here is read by the screens, which
 * redraw when it changes.
 */
object App {
    // ---------------- Settings ----------------
    var accent by mutableStateOf(runCatching { AccentChoice.valueOf(Prefs.string("accent") ?: "") }.getOrDefault(AccentChoice.Red))
        private set
    fun changeAccent(a: AccentChoice) { accent = a; Prefs.set("accent", a.name) }
    var theme by mutableStateOf(runCatching { ThemeMode.valueOf(Prefs.string("theme") ?: "") }.getOrDefault(ThemeMode.System))
        private set
    fun changeTheme(t: ThemeMode) { theme = t; Prefs.set("theme", t.name) }
    var songSort by mutableStateOf(runCatching { SongSort.valueOf(Prefs.string("songSort") ?: "") }.getOrDefault(SongSort.Artist))
        private set
    fun changeSongSort(s: SongSort) { songSort = s; Prefs.set("songSort", s.name) }
    var albumSort by mutableStateOf(runCatching { AlbumSort.valueOf(Prefs.string("albumSort") ?: "") }.getOrDefault(AlbumSort.Artist))
        private set
    fun changeAlbumSort(s: AlbumSort) { albumSort = s; Prefs.set("albumSort", s.name) }
    var smartShuffle by mutableStateOf(Prefs.bool("smartShuffle", true))
        private set
    fun changeSmartShuffle(on: Boolean) { smartShuffle = on; Prefs.set("smartShuffle", on) }
    var quality by mutableStateOf(runCatching { StreamQuality.valueOf(Prefs.string("quality") ?: "") }.getOrDefault(StreamQuality.Original))
        private set
    fun changeQuality(q: StreamQuality) { quality = q; Prefs.set("quality", q.name) }
    var hideCopies by mutableStateOf(Prefs.bool("hideCopies", true))
        private set
    fun changeHideCopies(on: Boolean) { hideCopies = on; Prefs.set("hideCopies", on); rebuildLibrary() }
    var preferBetterCopy by mutableStateOf(Prefs.bool("betterCopy", true))
        private set
    fun changePreferBetterCopy(on: Boolean) { preferBetterCopy = on; Prefs.set("betterCopy", on) }
    var artColors by mutableStateOf(Prefs.bool("artColors", true))
        private set
    fun changeArtColors(on: Boolean) { artColors = on; Prefs.set("artColors", on) }
    var musicFolders by mutableStateOf(Prefs.string("musicFolders")?.split('\n')?.filter { it.isNotBlank() } ?: defaultMusicFolders())
        private set
    fun changeMusicFolders(list: List<String>) {
        musicFolders = list.distinct()
        Prefs.set("musicFolders", musicFolders.joinToString("\n"))
        scanLocal()
    }

    private fun defaultMusicFolders(): List<String> =
        listOfNotNull(File(System.getProperty("user.home"), "Music").takeIf { it.isDirectory }?.absolutePath)

    // ---------------- Server ----------------
    var server by mutableStateOf(Files.load(ServerConfig.serializer(), "server.json"))
        private set
    var librarySyncing by mutableStateOf(false)
        private set
    var libraryStatus by mutableStateOf<String?>(null)
    var localScanning by mutableStateOf(false)
        private set
    /** While scanning: files read so far, and files found (0 while still looking). */
    var scanDone by mutableStateOf(0)
        private set
    var scanTotal by mutableStateOf(0)
        private set

    // ---------------- The library ----------------
    var serverSongs by mutableStateOf(Files.load(ListSerializer(Song.serializer()), "server_library.json") ?: emptyList())
        private set
    var localSongs by mutableStateOf(LocalMusic.cached())
        private set
    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    var songsById by mutableStateOf<Map<String, Song>>(emptyMap())
        private set
    var albums by mutableStateOf<List<Album>>(emptyList())
        private set
    var albumsById by mutableStateOf<Map<String, Album>>(emptyMap())
        private set
    var artists by mutableStateOf<List<Artist>>(emptyList())
        private set
    var hiddenCopies by mutableStateOf(0)
        private set
    /** A PC song → its server copy's id; and back. */
    var serverCopyOfLocal: Map<String, String> = emptyMap()
        private set
    var localCopyOfServer: Map<String, String> = emptyMap()
        private set
    var serverById: Map<String, Song> = emptyMap()
        private set
    /** The PC's music has been read (server sync waits for it, or PC songs would look removed). */
    var libraryReady by mutableStateOf(false)
        private set

    // ---------------- What only this app has (synced) ----------------
    var state by mutableStateOf(Files.load(LibraryState.serializer(), "library.json") ?: LibraryState())
        private set
    var favoriteIds by mutableStateOf(state.favorites.toSet())
        private set
    var playCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var lastPlayed by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    private var libraryGroupOf: Map<String, LinkGroup> = emptyMap()
    private var playlistGroupOf: Map<String, Map<String, LinkGroup>> = emptyMap()

    var snack by mutableStateOf<String?>(null)
    fun showSnack(text: String) { snack = text }

    var syncTick by mutableStateOf(0)
        private set
    fun syncStatusChanged() { syncTick++ }

    fun start() {
        indexState()
        rebuildLibrary()
        scanLocal()
        appScope.launch {
            if (server != null) syncLibrary(quiet = true)
        }
        Offline.start()
        // A PC stays on for days: look for new Last.fm scrobbles every hour (fetched once a day).
        appScope.launch {
            while (true) {
                kotlinx.coroutines.delay(30_000)
                LastFm.refreshIfDue()
                kotlinx.coroutines.delay(60 * 60_000L)
            }
        }
    }

    // ---------------- Loading ----------------

    fun scanLocal() {
        if (localScanning) return
        localScanning = true
        val folders = musicFolders
        val skip = Downloads.folder.absolutePath
        appScope.launch {
            scanDone = 0; scanTotal = 0
            val t0 = System.currentTimeMillis()
            val found = withContext(Dispatchers.IO) {
                LocalMusic.scan(folders, skip) { done, total -> appScope.launch(Dispatchers.Main) { scanDone = done; scanTotal = total } }
            }
            localSongs = found
            DebugLog.info("library", "Read ${found.size} songs from ${folders.size} PC folders in ${(System.currentTimeMillis() - t0) / 1000} s")
            localScanning = false
            rebuildLibrary()
            libraryReady = true
            Player.restore()
            Sync.sync()
        }
    }

    suspend fun syncLibrary(quiet: Boolean = false) {
        val c = server ?: return
        if (librarySyncing) return
        librarySyncing = true
        if (!quiet) libraryStatus = "Syncing…"
        try {
            val t0 = System.currentTimeMillis()
            val found = withContext(Dispatchers.IO) { Subsonic.allSongs(c) }
            serverSongs = found
            DebugLog.info("server", "Library synced: ${found.size} songs in ${(System.currentTimeMillis() - t0) / 1000} s")
            withContext(Dispatchers.IO) { Files.save(found, ListSerializer(Song.serializer()), "server_library.json") }
            rebuildLibrary()
            if (!quiet) libraryStatus = "Up to date: ${songCount(found.size)}."
            Sync.sync()
        } catch (e: Exception) {
            libraryStatus = e.message
            DebugLog.warn("server", "Library sync failed", e)
        }
        librarySyncing = false
    }

    suspend fun connect(url: String, user: String, password: String) {
        val c = Subsonic.makeConfig(url, user, password)
        libraryStatus = "Connecting…"
        try {
            withContext(Dispatchers.IO) { Subsonic.call(c, "ping") }
            server = c
            Files.save(c, ServerConfig.serializer(), "server.json")
            Sync.reset()
            syncLibrary()
        } catch (e: Exception) {
            libraryStatus = e.message
            DebugLog.warn("server", "Couldn't connect", e)
        }
    }

    fun disconnect() {
        server = null
        Files.file("server.json").delete()
        serverSongs = emptyList()
        Files.file("server_library.json").delete()
        Sync.reset()
        libraryStatus = null
        rebuildLibrary()
    }

    /** Joins the server's songs and the PC's, hides duplicates, builds albums and artists. */
    fun rebuildLibrary() {
        val local = localSongs
        val serverForLocal = HashMap<String, String>()
        val localForServer = HashMap<String, String>()
        val kept = ArrayList<Song>()
        if (hideCopies && local.isNotEmpty()) {
            val byTitleAlbum = local.groupBy { matchKey(it.title) + "|" + matchKey(it.album) }
            for (s in serverSongs) {
                val artistsOfS = setOf(matchKey(s.artist), matchKey(s.libraryArtist))
                val copy = byTitleAlbum[matchKey(s.title) + "|" + matchKey(s.album)]?.firstOrNull { d ->
                    (setOf(matchKey(d.artist), matchKey(d.libraryArtist)) intersect artistsOfS).isNotEmpty() &&
                        (d.duration <= 0 || s.duration <= 0 || kotlin.math.abs(d.duration - s.duration) <= 4)
                }
                if (copy != null) { serverForLocal[copy.id] = s.id; localForServer[s.id] = copy.id } else kept += s
            }
        } else kept += serverSongs
        serverCopyOfLocal = serverForLocal
        localCopyOfServer = localForServer
        serverById = serverSongs.associateBy { it.id }
        hiddenCopies = serverSongs.size - kept.size
        val all = local + kept
        songs = all
        songsById = all.associateBy { it.id }

        albums = all.groupBy { it.albumId }.map { (id, list) ->
            val sorted = list.sortedWith(compareBy<Song>({ it.disc }, { it.track }, { nameKey(it.title) }))
            val first = sorted.first()
            Album(id, first.album, first.libraryArtist, sorted.maxOf { it.year }, sorted, sorted.maxOf { it.created })
        }.sortedWith(compareBy<Album>({ nameKey(it.artist) }, { it.year }, { nameKey(it.title) }))
        albumsById = albums.associateBy { it.id }
        artists = albums.groupBy { nameKey(it.artist) }.values.map { list ->
            Artist(list.first().artist, list.sortedBy { it.year }, list.flatMap { it.songs })
        }.sortedBy { nameKey(it.name) }
        recountPlays()
        adoptLocalCopies()
    }

    /** The song shown for [id] (a hidden server copy's PC copy, or the song itself). */
    fun song(id: String): Song? = songsById[id] ?: localCopyOfServer[id]?.let { songsById[it] }
    fun songs(ids: List<String>): List<Song> {
        val seen = HashSet<String>()
        return ids.mapNotNull { song(it) }.filter { seen.add(it.id) }
    }
    fun canonical(id: String): String = localCopyOfServer[id] ?: id

    /** The server copy of a song (itself, for a server song), for streaming, radio and sync. */
    fun serverSong(s: Song): Song? = if (s.isLocal) serverCopyOfLocal[s.id]?.let { serverById[it] } else s

    fun isLossless(s: Song): Boolean = com.linkedplayer.shared.AudioFormat.isLossless(s.suffix, s.bitDepth, s.bitRate)

    /**
     * Play the better copy: a PC song whose file is compressed while the server has it lossless
     * streams the server's copy (at Original quality), like on the phones.
     */
    fun betterServerCopy(s: Song): Song? {
        if (!preferBetterCopy || !s.isLocal || quality != StreamQuality.Original || isLossless(s)) return null
        return serverSong(s)?.takeIf { isLossless(it) }
    }

    /** Favorites, links and playlists saved under a server id point at the PC's copy once there is one. */
    private fun adoptLocalCopies() {
        if (localCopyOfServer.isEmpty()) return
        fun fix(ids: List<String>): List<String> { val seen = HashSet<String>(); return ids.map(::canonical).filter { seen.add(it) } }
        val s = state
        val fixed = s.copy(
            favorites = fix(s.favorites),
            groups = s.groups.map { it.copy(songIds = fix(it.songIds)) },
            playlists = s.playlists.map { p -> p.copy(songIds = fix(p.songIds), groups = p.groups.map { it.copy(songIds = fix(it.songIds)) }) },
        )
        if (fixed != s) change { fixed }
    }

    // ---------------- Changes to the synced data ----------------

    /** Every change goes through here: saved at once, synced half a minute later. */
    fun change(f: (LibraryState) -> LibraryState) {
        val before = state
        val after = f(before)
        if (after == before) return
        state = after
        indexState()
        if (after.plays.size != before.plays.size) recountPlays()
        val snapshot = after
        appScope.launch(Dispatchers.IO) { Files.save(snapshot, LibraryState.serializer(), "library.json") }
        val onlyListening = after.copy(plays = emptyList(), history = emptyList()) ==
            before.copy(plays = emptyList(), history = emptyList())
        Sync.syncSoon(if (onlyListening) 15 * 60_000L else 30_000L)
    }

    /** What server sync merged (no new sync for that). */
    fun replaceFromSync(s: LibraryState) {
        state = s
        indexState()
        recountPlays()
        appScope.launch(Dispatchers.IO) { Files.save(s, LibraryState.serializer(), "library.json") }
    }

    private fun indexState() {
        favoriteIds = state.favorites.toSet()
        val lib = HashMap<String, LinkGroup>()
        for (g in state.groups) for (id in g.songIds) lib[id] = g
        libraryGroupOf = lib
        playlistGroupOf = state.playlists.associate { p -> p.id to buildMap { for (g in p.groups) for (id in g.songIds) put(id, g) } }
    }

    private fun recountPlays() {
        val counts = HashMap<String, Int>()
        val last = HashMap<String, Long>()
        for (p in state.plays) {
            val id = canonical(p.song)
            counts[id] = (counts[id] ?: 0) + 1
            last[id] = maxOf(last[id] ?: 0L, p.start)
        }
        playCounts = counts
        lastPlayed = last
    }

    fun playCount(s: Song) = playCounts[s.id] ?: 0

    // ---------------- Favorites ----------------

    fun isFavorite(s: Song) = s.id in favoriteIds
    fun isFavorite(a: Album) = a.id in state.favoriteAlbums
    fun isFavorite(a: Artist) = nameKey(a.name) in state.favoriteArtists
    fun toggleFavorite(s: Song) = setFavorite(listOf(s), !isFavorite(s))

    fun setFavorite(list: List<Song>, on: Boolean) {
        val changed = list.filter { isFavorite(it) != on }
        if (changed.isEmpty()) return
        val ids = changed.map { it.id }.toSet()
        change { s -> s.copy(favorites = if (on) changed.map { it.id } + s.favorites.filter { it !in ids } else s.favorites.filter { it !in ids }) }
        changed.forEach { LastFm.loveIfWanted(it, on) }
        val what = if (changed.size == 1) "" else songCount(changed.size) + " "
        showSnack(if (on) "Added ${what}to Favorite Songs" else "Removed ${what}from Favorite Songs")
    }

    fun toggleFavorite(a: Album) {
        val on = !isFavorite(a)
        change { s -> s.copy(favoriteAlbums = if (on) s.favoriteAlbums + a.id else s.favoriteAlbums - a.id) }
    }

    fun toggleFavorite(a: Artist) {
        val key = nameKey(a.name)
        val on = !isFavorite(a)
        change { s -> s.copy(favoriteArtists = if (on) s.favoriteArtists + key else s.favoriteArtists - key) }
    }

    val favoriteSongs: List<Song> get() = songs(state.favorites)

    /** Favorite Songs is shown as a playlist: reorder it like one. */
    /** Favorite Songs in a new order (dragging; linked blocks already kept whole). */
    fun setFavoritesOrder(shown: List<String>) {
        change { s -> s.copy(favorites = shown + s.favorites.filter { it !in shown && canonical(it) !in shown }) }
    }

    /** A playlist in a new order (dragging; linked blocks already kept whole). */
    fun setPlaylistOrder(id: String, shown: List<String>) = editPlaylistList(id) { p ->
        p.copy(songIds = shown + p.songIds.filter { it !in shown && canonical(it) !in shown })
    }

    fun moveFavorite(from: Int, to: Int) {
        val shown = favoriteSongs.map { it.id }.toMutableList()
        if (from !in shown.indices || to !in shown.indices) return
        shown.add(to, shown.removeAt(from))
        val rest = state.favorites.filter { it !in shown && canonical(it) !in shown }
        change { s -> s.copy(favorites = shown + rest) }
    }

    /**
     * After a song was dragged in a playlist (or Favorite Songs): its linked songs come along, so a
     * group always stays together and in order, like on the phone.
     */
    fun gatherLinked(playlistId: String, movedId: String) {
        val g = group(movedId, if (playlistId == "favorites") null else playlistId) ?: return
        if (playlistId == "favorites") {
            val shown = favoriteSongs.map { it.id }
            val order = gatherGroup(shown, movedId, g.songIds)
            if (order != shown) change { s -> s.copy(favorites = order + s.favorites.filter { it !in order && canonical(it) !in order }) }
        } else editPlaylistList(playlistId) { p ->
            val shown = songs(p.songIds).map { it.id }
            val order = gatherGroup(shown, movedId, g.songIds)
            if (order == shown) p else p.copy(songIds = order + p.songIds.filter { it !in order && canonical(it) !in order })
        }
    }

    // ---------------- Links ----------------

    /** Links that apply when shuffling: a playlist's own first (they win), then library-wide ones. */
    fun shuffleGroups(playlistId: String?): List<LinkGroup> =
        (playlistId?.let { id -> state.playlists.firstOrNull { it.id == id }?.groups } ?: emptyList()) + state.groups

    fun groupsFor(playlistId: String?): List<LinkGroup> =
        if (playlistId == null) state.groups else state.playlists.firstOrNull { it.id == playlistId }?.groups ?: emptyList()

    private fun setGroups(groups: List<LinkGroup>, playlistId: String?) = change { s ->
        if (playlistId == null) s.copy(groups = groups)
        else s.copy(playlists = s.playlists.map { if (it.id == playlistId) it.copy(groups = groups) else it })
    }

    /** Links songs in the given order; a song is in one group at most (per playlist). */
    fun link(ids: List<String>, playlistId: String? = null) {
        val unique = ids.distinct()
        if (unique.size < 2) return
        val set = unique.toSet()
        val cleaned = groupsFor(playlistId).map { it.copy(songIds = it.songIds.filter { id -> id !in set }) }.filter { it.songIds.size >= 2 }
        setGroups(cleaned + LinkGroup(UUID.randomUUID().toString(), unique), playlistId)
        DebugLog.info("library", "Linked ${unique.size} songs" + if (playlistId == null) " (everywhere)" else " in playlist \"${playlist(playlistId)?.name}\"")
        showSnack("Linked ${unique.size} songs" + if (playlistId == null) "" else " in this playlist")
    }

    fun unlink(groupId: String, playlistId: String? = null) {
        DebugLog.info("library", "Unlinked a group" + if (playlistId == null) "" else " (in a playlist)")
        setGroups(groupsFor(playlistId).filter { it.id != groupId }, playlistId)
        showSnack("Songs unlinked")
    }

    fun setGroupColor(groupId: String, color: Int?, playlistId: String? = null) =
        setGroups(groupsFor(playlistId).map { if (it.id == groupId) it.copy(color = color) else it }, playlistId)

    fun moveInGroup(groupId: String, from: Int, to: Int, playlistId: String? = null) =
        setGroups(groupsFor(playlistId).map { g ->
            if (g.id != groupId || from !in g.songIds.indices || to !in g.songIds.indices) g
            else g.copy(songIds = g.songIds.toMutableList().apply { add(to, removeAt(from)) })
        }, playlistId)

    /** The group a song is in (a playlist's own links win). */
    fun group(songId: String, playlistId: String? = null): LinkGroup? =
        playlistId?.let { playlistGroupOf[it]?.get(songId) } ?: libraryGroupOf[songId]

    /** A song with the rest of its linked group, in order. */
    fun withGroup(s: Song, playlistId: String? = null): List<Song> = group(s.id, playlistId)?.let { songs(it.songIds) } ?: listOf(s)

    /** Shuffles keeping linked songs together; smart also spreads artists out (shared Kotlin code). */
    fun linkedShuffle(list: List<Song>, smart: Boolean = smartShuffle, playlistId: String? = null): List<Song> {
        val order = linkedShuffleIds(list.map { it.id }, list.map { it.libraryArtist }, shuffleGroups(playlistId).map { it.songIds }, smart)
        val byId = list.associateBy { it.id }
        return order.mapNotNull { byId[it] }
    }

    // ---------------- Playlists ----------------

    val sortedPlaylists: List<Playlist> get() = state.playlists.filter { it.favorite } + state.playlists.filter { !it.favorite }
    fun playlist(id: String) = state.playlists.firstOrNull { it.id == id }

    fun createPlaylist(name: String, songIds: List<String> = emptyList()): String {
        val p = Playlist(UUID.randomUUID().toString(), name.trim().ifBlank { "New Playlist" }, songIds = songIds.distinct())
        change { s -> s.copy(playlists = s.playlists + p) }
        DebugLog.info("library", "Created playlist \"${p.name}\" with ${p.songIds.size} songs")
        showSnack("Created ${p.name}")
        return p.id
    }

    fun deletePlaylist(id: String) {
        val name = playlist(id)?.name ?: "playlist"
        change { s -> s.copy(playlists = s.playlists.filter { it.id != id }) }
        DebugLog.info("library", "Deleted playlist \"$name\"")
        showSnack("Deleted \"$name\"")
    }

    private fun editPlaylistList(id: String, f: (Playlist) -> Playlist) = change { s -> s.copy(playlists = s.playlists.map { if (it.id == id) f(it) else it }) }

    fun addToPlaylist(id: String, ids: List<String>) {
        val name = playlist(id)?.name ?: return
        editPlaylistList(id) { p -> p.copy(songIds = (p.songIds + ids).distinct()) }
        showSnack(if (ids.size == 1) "Added to $name" else "Added ${ids.size} songs to $name")
    }

    fun removeFromPlaylist(id: String, ids: Set<String>) {
        DebugLog.info("library", "Removed ${ids.size} songs from playlist \"${playlist(id)?.name}\"")
        editPlaylistList(id) { p -> p.copy(songIds = p.songIds.filter { it !in ids }) }
    }

    fun movePlaylistSong(id: String, from: Int, to: Int) = editPlaylistList(id) { p ->
        val shown = songs(p.songIds).map { it.id }.toMutableList()
        if (from !in shown.indices || to !in shown.indices) p
        else {
            shown.add(to, shown.removeAt(from))
            p.copy(songIds = shown + p.songIds.filter { it !in shown && canonical(it) !in shown })
        }
    }

    fun editPlaylist(id: String, name: String, description: String, art: String?, removeArt: Boolean) = editPlaylistList(id) { p ->
        p.copy(
            name = name.trim().ifBlank { p.name },
            description = description.trim(),
            art = if (art != null) art else if (removeArt) null else p.art,
        )
    }

    fun toggleFavorite(p: Playlist) = editPlaylistList(p.id) { it.copy(favorite = !it.favorite) }

    // ---------------- Plays and History ----------------

    fun recordPlay(s: Song, startedAtSec: Long, length: Double) =
        change { st -> st.copy(plays = st.plays + PlayRecord(s.id, startedAtSec, length.toLong())) }

    fun addHistory(s: Song) = change { st -> st.copy(history = (st.history + HistoryEntry(s.id, System.currentTimeMillis())).takeLast(500)) }

    fun clearHistory() = change { st -> st.copy(history = emptyList(), historyClearedAt = System.currentTimeMillis()) }

    // ---------------- Lists ----------------

    val recentlyAdded: List<Song> get() = songs.sortedByDescending { it.created }.take(100)
    val mostPlayed: List<Song> get() = songs.filter { (playCounts[it.id] ?: 0) > 0 }.sortedByDescending { playCounts[it.id] ?: 0 }
    val recentlyPlayed: List<Song> get() = songs.filter { lastPlayed[it.id] != null }.sortedByDescending { lastPlayed[it.id] ?: 0 }
    val neverPlayed: List<Song> get() = sortSongs(songs.filter { playCounts[it.id] == null }, SongSort.Artist)

    fun sortSongs(list: List<Song>, sort: SongSort): List<Song> = when (sort) {
        SongSort.Title -> list.sortedBy { nameKey(it.title) }
        SongSort.Recent -> list.sortedByDescending { it.created }
        SongSort.Artist -> list.sortedWith(compareBy<Song>({ nameKey(it.libraryArtist) }, { it.year }, { nameKey(it.album) }, { it.disc }, { it.track }))
    }

    fun sortAlbums(list: List<Album>, sort: AlbumSort): List<Album> = when (sort) {
        AlbumSort.Artist -> list
        AlbumSort.Newest -> list.sortedByDescending { it.year }
        AlbumSort.Oldest -> list.sortedBy { it.year }
        AlbumSort.Recent -> list.sortedByDescending { it.created }
    }

    /** The cover from the server (for a PC song, its server copy's), if there is one. */
    fun coverUrl(s: Song, size: Int = 600): String? {
        val c = server ?: return null
        val art = s.coverArt ?: serverCopyOfLocal[s.id]?.let { serverById[it]?.coverArt } ?: return null
        return Subsonic.coverUrl(c, art, size)
    }
}

/**
 * [order] with the rest of [moved]'s linked [group] brought next to it, in the group's order (the
 * ones before it in the group just before it, the rest just after). Pure; tested.
 */
fun gatherGroup(order: List<String>, moved: String, group: List<String>): List<String> {
    if (moved !in group || moved !in order) return order
    val members = group.filter { it in order }
    if (members.size < 2) return order
    val rest = order.filter { it !in members || it == moved }
    val at = rest.indexOf(moved)
    return rest.subList(0, at) + members + rest.subList(at + 1, rest.size)
}

