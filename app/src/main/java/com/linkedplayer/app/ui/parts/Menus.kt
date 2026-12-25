package com.linkedplayer.app.ui.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownloadOff
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.linkedplayer.app.addToQueue
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.playNext
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.state.startRadio
import com.linkedplayer.app.ui.library.LibraryDialog
import com.linkedplayer.app.ui.library.LibraryPage

/** One line of a ⋯ menu. */
internal class MenuItem(val label: String, val icon: ImageVector, val action: () -> Unit)

/** The "⋯" button, on a song's row or in a page's bar. */
@Composable
internal fun MoreMenu(tint: Color? = null, items: () -> List<MenuItem>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreHoriz, contentDescription = "More options", tint = tint ?: LocalBarTint.current ?: Secondary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // Worked out when it opens, not for every row while the list scrolls.
            items().forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.label) },
                    leadingIcon = { Icon(item.icon, contentDescription = null) },
                    onClick = { open = false; item.action() },
                )
            }
        }
    }
}

/** Queues [songs] next or last, and says so. [with]: how many of them came along as linked songs. */
internal fun LibraryPage.queue(songs: List<Song>, next: Boolean, with: Int = 0) {
    if (next) controller?.playNext(songs) else controller?.addToQueue(songs)
    vm.showSnack((if (next) "Playing next" else "Added to queue") + if (with > 0) " (with $with linked)" else "")
}

/** Queues [song] with its whole linked group (in a [playlist], its own links first). */
internal fun LibraryPage.queueLinked(song: Song, playlist: Playlist?, next: Boolean) =
    vm.withGroup(song, playlist).let { queue(it, next, with = it.size - 1) }

private fun LibraryPage.addToPlaylist(songs: List<Song>, except: Playlist?) =
    MenuItem(if (except != null) "Add to another playlist…" else "Add to playlist…", Icons.AutoMirrored.Filled.PlaylistAdd) {
        show(LibraryDialog.AddToPlaylist(songs, except?.id))
    }

private fun queueItems(queue: (next: Boolean) -> Unit) = listOf(
    MenuItem("Play next", Icons.AutoMirrored.Filled.PlaylistPlay) { queue(true) },
    MenuItem("Add to queue", Icons.AutoMirrored.Filled.QueueMusic) { queue(false) },
)

private fun favorite(on: Boolean, action: () -> Unit) =
    if (on) MenuItem("Remove from Favorite Songs", Icons.Filled.Star, action) else MenuItem("Favorite", Icons.Filled.StarOutline, action)

/** Download / Remove download, for server songs. */
private fun LibraryPage.downloads(songs: List<Song>): List<MenuItem> {
    val remote = songs.filter { RemoteLibrary.isRemote(it.id) }
    val done = remote.filter { vm.downloads.isDone(it) }
    return buildList {
        if (done.size < remote.size) add(MenuItem(if (remote.size == 1) "Download" else "Download all", Icons.Filled.Download) { vm.downloads.ask(remote) })
        if (done.isNotEmpty()) add(MenuItem(if (done.size == 1) "Remove download" else "Remove downloads", Icons.Filled.FileDownloadOff) { vm.downloads.remove(done) })
    }
}

/**
 * Everything in a song's ⋯ menu, the same on every page: queue it, add it to a playlist, favorite
 * it, go to its album or artist (unless you're already there), edit or download it. A page's
 * [own] items (Remove from playlist) come first. Queuing a linked song brings its whole group, in order.
 */
internal fun LibraryPage.songMenu(
    song: Song,
    playlist: Playlist? = null,
    own: List<MenuItem> = emptyList(),
    onAlbumPage: Boolean = false,
    playFromHere: (() -> Unit)? = null,
): List<MenuItem> = buildList {
    addAll(own)
    val group = vm.withGroup(song, playlist)
    // Tapping a linked song plays its group from the top; this starts right at this song.
    if (playFromHere != null && group.size > 1 && group.first().id != song.id) add(MenuItem("Play from here", Icons.Filled.PlayArrow, playFromHere))
    add(addToPlaylist(listOf(song), playlist))
    addAll(queueItems { next -> queueLinked(song, playlist, next) })
    // A linked song can also be queued on its own.
    if (group.size > 1) add(MenuItem("Add just this song to queue", Icons.Filled.MusicNote) { queue(listOf(song), next = false) })
    add(favorite(song.id in vm.lists.favoriteIds) { vm.lists.toggleFavorite(song) })
    add(MenuItem("Start radio", Icons.Filled.Radio) { vm.startRadio(controller, song) })
    addAll(downloads(listOf(song)))
    if (!onAlbumPage) vm.albumIdFor(song.id)?.let { id -> add(MenuItem("Go to album", Icons.Filled.Album) { open("album/$id") }) }
    (vm.findArtist(song.artist) ?: vm.findArtist(song.albumArtist))?.let { a ->
        add(MenuItem("Go to artist", Icons.Filled.Person) { open("artist/${a.name}") })
    }
    if (!RemoteLibrary.isRemote(song.id)) add(MenuItem("Edit info", Icons.Filled.Edit) { show(LibraryDialog.EditSong(song)) })
}

/** The ⋯ menu of a whole album, artist or [playlist]. */
internal fun LibraryPage.listMenu(songs: List<Song>, playlist: Playlist? = null): List<MenuItem> = buildList {
    add(addToPlaylist(songs, playlist))
    addAll(queueItems { next -> queue(songs, next) })
    if (songs.isNotEmpty()) add(MenuItem("Start radio", Icons.Filled.Radio) { vm.startRadio(controller, songs.random()) })
    addAll(downloads(songs))
}

/** The ⋯ menu while songs are picked: link them, the page's [own] items, then queue, playlist and favorite. */
internal fun SongRows.pickedMenu(own: List<MenuItem>): List<MenuItem> {
    val vm = page.vm
    val ids = picked.toList()
    val songs = vm.songsFor(ids)
    val allFavorite = songs.isNotEmpty() && songs.all { it.id in vm.lists.favoriteIds }
    val items = buildList {
        addAll(own)
        add(page.addToPlaylist(songs, playlist))
        addAll(queueItems { next -> page.queue(vm.withGroups(songs, playlist?.id), next) })
        add(favorite(allFavorite) { vm.lists.setFavorite(songs, !allFavorite) })
    }
    // Each of them ends the picking, except linking a single song: that only says why it can't.
    val link = MenuItem(if (playlist != null) "Link in this playlist" else "Link", Icons.Filled.Link) {
        if (ids.size < 2) vm.showSnack("Select at least 2 songs to link")
        else { vm.lists.link(ids, playlist?.id); picked.clear() }
    }
    return listOf(link) + items.map { MenuItem(it.label, it.icon) { it.action(); picked.clear() } }
}
