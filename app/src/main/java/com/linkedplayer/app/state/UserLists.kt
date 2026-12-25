package com.linkedplayer.app.state

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.HandRemovals
import com.linkedplayer.app.library.LibraryLinks
import com.linkedplayer.app.library.LibraryStore
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.LinkedMove
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.PlaylistArt
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.ListUndo
import com.linkedplayer.shared.SyncData
import com.linkedplayer.shared.songCount

/**
 * What you made of your music: Favorite Songs (and favorite albums and artists), playlists, and
 * which songs are linked. Every change is saved at once, and most can be taken back (Undo).
 *
 * Links are library-wide, or only count inside one playlist: `playlistId` null means library-wide.
 * Part of [AppViewModel], as `vm.lists`.
 */
class UserLists(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val store = LibraryStore(app)

    /** Favorite song ids, newest first, and the same ids as a set for quick lookups. */
    var favorites by mutableStateOf(emptyList<Long>())
        private set
    var favoriteIds by mutableStateOf(emptySet<Long>())
        private set
    var favoriteAlbumIds by mutableStateOf(emptySet<Long>())
        private set
    var favoriteArtistKeys by mutableStateOf(emptySet<String>())
        private set
    /** Library-wide links. */
    var groups by mutableStateOf(emptyList<LinkGroup>())
        private set
    var playlists by mutableStateOf(emptyList<Playlist>())
        private set

    init { reload() }

    /** Reads everything again, after a sync or the watch changed it underneath the screens. */
    fun reload() {
        show(favorites = store.loadFavorites(), groups = store.loadGroups())
        playlists = store.loadPlaylists()
        favoriteAlbumIds = store.loadFavoriteAlbums()
        favoriteArtistKeys = store.loadFavoriteArtists()
    }

    private fun show(favorites: List<Long> = this.favorites, groups: List<LinkGroup> = this.groups) {
        this.favorites = favorites
        favoriteIds = favorites.toSet()
        this.groups = groups
        // Tapping a linked song plays its group from the top.
        LibraryLinks.groups = groups.map { it.songIds }
    }

    internal fun saveFavorites(ids: List<Long>) {
        show(favorites = ids)
        store.saveFavorites(ids)
    }

    private fun saveGroups(new: List<LinkGroup>) {
        show(groups = new)
        store.saveGroups(new)
        vm.groupArt.refresh()
    }

    private fun savePlaylists(new: List<Playlist>) {
        playlists = new
        store.savePlaylists(new)
        vm.groupArt.refresh()
    }

    private fun changePlaylist(id: String, change: (Playlist) -> Playlist) = savePlaylists(playlists.map { if (it.id == id) change(it) else it })

    // ---- Undo ----

    /** Does [change] and says [message], with Undo: that takes back only this change, not what happened since (a sync, say). */
    private fun undoable(message: String, onUndo: () -> Unit = {}, change: () -> Unit) {
        val (oldFavorites, oldGroups, oldPlaylists) = Triple(favorites, groups, playlists)
        change()
        val (newFavorites, newGroups, newPlaylists) = Triple(favorites, groups, playlists)
        vm.showSnack(message, "Undo") {
            if (oldFavorites != newFavorites) saveFavorites(ListUndo.undo(favorites, oldFavorites, newFavorites))
            if (oldGroups != newGroups) saveGroups(undoGroups(groups, oldGroups, newGroups))
            if (oldPlaylists != newPlaylists) savePlaylists(
                ListUndo.undo(playlists, oldPlaylists, newPlaylists, Playlist::id) { now, old, new ->
                    now.copy(songIds = ListUndo.undo(now.songIds, old.songIds, new.songIds), groups = undoGroups(now.groups, old.groups, new.groups))
                }
            )
            onUndo()
        }
    }

    private fun undoGroups(now: List<LinkGroup>, old: List<LinkGroup>, new: List<LinkGroup>) =
        ListUndo.undo(now, old, new, LinkGroup::id) { group, before, _ -> group.copy(songIds = before.songIds) }

    // ---- Favorites ----

    fun toggleFavorite(song: Song) = setFavorite(listOf(song), song.id !in favoriteIds)

    /** Favorites or unfavorites several songs at once. */
    fun setFavorite(songs: List<Song>, favorite: Boolean) {
        val changed = songs.filter { (it.id in favoriteIds) != favorite }
        if (changed.isEmpty()) return
        val ids = changed.map { it.id }.toSet()
        if (!favorite) HandRemovals.note(app, SyncData.FAVORITES_LIST, ids)
        fun love(on: Boolean) = changed.forEach { LastFm.loveIfWanted(app, it, on) }
        val what = if (changed.size == 1) "" else songCount(changed.size) + " "
        undoable(if (favorite) "Added ${what}to Favorite Songs" else "Removed ${what}from Favorite Songs", onUndo = { love(!favorite) }) {
            saveFavorites((if (favorite) ids.toList() else emptyList()) + favorites.filterNot { it in ids })
        }
        love(favorite)
    }

    /** Favorite Songs is shown as a playlist: drag to reorder it. */
    fun moveFavorite(fromId: Long, toId: Long) {
        val from = favorites.indexOf(fromId)
        val to = favorites.indexOf(toId)
        if (from >= 0 && to >= 0 && from != to) saveFavorites(favorites.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun isFavorite(album: Album) = album.id in favoriteAlbumIds
    fun isFavorite(artist: Artist) = Sorting.nameKey(artist.name) in favoriteArtistKeys

    private fun sayFavorite(what: String, on: Boolean) = vm.showSnack(if (on) "Added $what to favorites" else "Removed $what from favorites")

    fun toggleFavorite(album: Album) {
        val on = !isFavorite(album)
        favoriteAlbumIds = if (on) favoriteAlbumIds + album.id else favoriteAlbumIds - album.id
        store.saveFavoriteAlbums(favoriteAlbumIds)
        sayFavorite("\"${album.title}\"", on)
    }

    fun toggleFavorite(artist: Artist) {
        val key = Sorting.nameKey(artist.name)
        val on = !isFavorite(artist)
        favoriteArtistKeys = if (on) favoriteArtistKeys + key else favoriteArtistKeys - key
        store.saveFavoriteArtists(favoriteArtistKeys)
        sayFavorite(artist.name, on)
    }

    fun toggleFavorite(playlist: Playlist) {
        changePlaylist(playlist.id) { it.copy(favorite = !playlist.favorite) }
        sayFavorite("\"${playlist.name}\"", !playlist.favorite)
    }

    // ---- Links ----

    fun groupsFor(playlistId: String?): List<LinkGroup> = if (playlistId == null) groups else playlistById(playlistId)?.groups.orEmpty()

    /** The links that apply in a playlist: its own first (they win), then the library-wide ones. */
    fun allGroups(playlistId: String?): List<LinkGroup> = if (playlistId == null) groups else groupsFor(playlistId) + groups

    /** How many linked groups there are: library-wide plus every playlist's own. */
    val groupCount: Int get() = groups.size + playlists.sumOf { it.groups.size }

    private fun setGroups(playlistId: String?, new: List<LinkGroup>) = if (playlistId == null) saveGroups(new) else changePlaylist(playlistId) { it.copy(groups = new) }

    private fun changeGroup(id: String, playlistId: String?, change: (LinkGroup) -> LinkGroup) =
        setGroups(playlistId, groupsFor(playlistId).map { if (it.id == id) change(it) else it })

    /** Links songs in the given order. A song can only be in one group (per playlist), so it's removed from any other. */
    fun link(ids: List<Long>, playlistId: String? = null) {
        val linked = ids.distinct()
        if (linked.size < 2) return
        log("Linked ${linked.size} songs" + (playlistId?.let { " in playlist \"${playlistById(it)?.name}\"" } ?: " (everywhere)"))
        undoable("Linked ${linked.size} songs" + if (playlistId == null) "" else " in this playlist") {
            val others = groupsFor(playlistId).map { it.copy(songIds = it.songIds - linked.toSet()) }.filter { it.songIds.size >= 2 }
            setGroups(playlistId, others + LinkGroup(LibraryStore.newId(), linked))
        }
    }

    fun unlinkGroup(groupId: String, playlistId: String? = null) {
        val group = groupsFor(playlistId).firstOrNull { it.id == groupId } ?: return
        log("Unlinked a group of ${group.songIds.size} songs" + if (playlistId == null) "" else " (in a playlist)")
        undoable("Songs unlinked") { setGroups(playlistId, groupsFor(playlistId) - group) }
    }

    /**
     * Removes every link, library-wide and in every playlist (the songs stay where they are).
     * Server sync passes it on, so the other devices lose them too.
     */
    fun unlinkAll() {
        val n = groupCount
        if (n == 0) return
        log("Unlink All: removed $n linked groups")
        undoable(if (n == 1) "1 linked group removed" else "$n linked groups removed") {
            saveGroups(emptyList())
            savePlaylists(playlists.map { it.copy(groups = emptyList()) })
        }
    }

    /** Custom bar color for a group (ARGB), or null for automatic. */
    fun setGroupColor(groupId: String, color: Int?, playlistId: String? = null) = changeGroup(groupId, playlistId) { it.copy(color = color) }

    /** Names a linked group by hand; null or blank goes back to the automatic name (from its songs). */
    fun renameGroup(groupId: String, name: String?, playlistId: String? = null) {
        val clean = name?.trim()?.ifEmpty { null }
        log("Renamed a linked group to ${clean?.let { "\"$it\"" } ?: "its automatic name"}")
        changeGroup(groupId, playlistId) { it.copy(name = clean) }
    }

    /** Swaps the group's song at [index] with the one [by] places further. */
    fun moveInGroup(groupId: String, index: Int, by: Int, playlistId: String? = null) = changeGroup(groupId, playlistId) { group ->
        if (index + by !in group.songIds.indices) group else group.copy(songIds = group.songIds.toMutableList().apply { add(index + by, removeAt(index)) })
    }

    /** Which linked group each song is in, inside [playlist] (its own links win over library-wide ones). */
    fun groupOf(playlist: Playlist): (Long) -> String? {
        val map = HashMap<Long, String>()
        (groups + playlist.groups).forEach { g -> g.songIds.forEach { map[it] = g.id } }
        return map::get
    }

    // ---- Playlists ----

    fun playlistById(id: String): Playlist? = playlists.firstOrNull { it.id == id }

    /** The playlist the queue was started from, whose own links count in it. */
    internal val queuePlaylist: Playlist? get() = QueueShuffle.playlistId?.let(::playlistById)

    /** Playlists for lists: favorites first, otherwise in the order they were made. */
    val sortedPlaylists: List<Playlist> get() = playlists.sortedByDescending { it.favorite }

    /** Makes a playlist and returns its id. */
    fun createPlaylist(name: String, songIds: List<Long> = emptyList()): String {
        val p = Playlist(LibraryStore.newId(), name.trim().ifBlank { "New playlist" }, songIds.distinct())
        savePlaylists(playlists + p)
        log("Created playlist \"${p.name}\" with ${p.songIds.size} songs")
        vm.showSnack("Created ${p.name}")
        return p.id
    }

    fun deletePlaylist(id: String) {
        val playlist = playlistById(id) ?: return
        log("Deleted playlist \"${playlist.name}\"")
        undoable("Deleted \"${playlist.name}\"") { savePlaylists(playlists - playlist) }
    }

    fun addToPlaylist(playlistId: String, ids: List<Long>) {
        val playlist = playlistById(playlistId) ?: return
        changePlaylist(playlistId) { it.copy(songIds = (it.songIds + ids).distinct()) }
        vm.showSnack(if (ids.size == 1) "Added to ${playlist.name}" else "Added ${ids.size} songs to ${playlist.name}")
    }

    /**
     * Saves a playlist's name, description and image. [newArt] is a new JPEG image; [removeArt]
     * goes back to the first song's artwork.
     */
    fun editPlaylist(id: String, name: String, description: String, newArt: ByteArray?, removeArt: Boolean) {
        val saved = newArt != null && PlaylistArt.save(app, id, newArt)
        if (newArt != null && !saved) vm.showSnack("Couldn't save the image")
        if (newArt == null && removeArt) PlaylistArt.delete(app, id)
        changePlaylist(id) {
            it.copy(
                name = name.trim().ifBlank { it.name }, description = description.trim(),
                artVersion = if (saved) System.currentTimeMillis() else if (newArt == null && removeArt) 0L else it.artVersion,
            )
        }
    }

    /**
     * Drag to reorder in a playlist: moves [songId] past [targetId]. Linked songs sitting together
     * move as one block, and other linked groups are jumped over whole, so links never get split.
     */
    fun moveInPlaylist(playlistId: String, songId: Long, targetId: Long) =
        changePlaylist(playlistId) { it.copy(songIds = LinkedMove.move(it.songIds, songId, targetId, groupOf(it))) }

    fun removeFromPlaylist(playlistId: String, songIds: Collection<Long>) {
        val ids = songIds.toSet()
        HandRemovals.note(app, playlistId, ids)
        log("Removed ${ids.size} songs from playlist \"${playlistById(playlistId)?.name}\"")
        undoable(if (ids.size == 1) "Removed from playlist" else "Removed ${ids.size} songs from playlist") {
            changePlaylist(playlistId) { it.copy(songIds = it.songIds.filterNot(ids::contains)) }
        }
    }

    /** Puts [newId] where [oldId] was in a playlist (a song that can't be found, swapped for the library's copy). */
    fun replaceInPlaylist(playlistId: String, oldId: Long, newId: Long) {
        log("Replaced a missing song in playlist \"${playlistById(playlistId)?.name}\"")
        undoable("Replaced") { changePlaylist(playlistId) { p -> p.withSongs { ids -> ids.map { if (it == oldId) newId else it } } } }
    }

    /**
     * Favorites, links and playlists saved under a server song's id now point at its phone copy
     * once the song is also on the phone (the server copy is hidden as a duplicate). Without this
     * the song quietly dropped out of those lists.
     */
    internal fun adoptPhoneCopies() {
        if (Dedup.phoneCopy.isEmpty()) return
        fun fix(ids: List<Long>) = ids.map(Dedup::canonical)
        fix(favorites).distinct().let { if (it != favorites) saveFavorites(it) }
        groups.map { it.copy(songIds = fix(it.songIds).distinct()) }.let { if (it != groups) saveGroups(it) }
        playlists.map { it.withSongs(::fix) }.let { if (it != playlists) savePlaylists(it) }
    }

    /** This playlist with its songs, and those of its links, changed by [change] (each song once). */
    private fun Playlist.withSongs(change: (List<Long>) -> List<Long>) =
        copy(songIds = change(songIds).distinct(), groups = groups.map { it.copy(songIds = change(it.songIds).distinct()) })

    private fun log(what: String) = DebugLog.info("library", what)
}
