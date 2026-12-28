package com.linkedplayer.app.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.AccentColor
import com.linkedplayer.app.ui.parts.AccentFill
import com.linkedplayer.app.ui.parts.Chevron
import com.linkedplayer.app.ui.parts.ConfirmDialog
import com.linkedplayer.app.ui.parts.CoverHeader
import com.linkedplayer.app.ui.parts.CoverPage
import com.linkedplayer.app.ui.parts.CoverPlayRow
import com.linkedplayer.app.ui.parts.CoverSource
import com.linkedplayer.app.ui.parts.DoneDialog
import com.linkedplayer.app.ui.parts.EditPlaylistDialog
import com.linkedplayer.app.ui.parts.EmptyNote
import com.linkedplayer.app.ui.parts.FavoriteToggle
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.IconCover
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.ListLength
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.MenuItem
import com.linkedplayer.app.ui.parts.MoreMenu
import com.linkedplayer.app.ui.parts.NameWithStar
import com.linkedplayer.app.ui.parts.NewPlaylistDialog
import com.linkedplayer.app.ui.parts.PickedBar
import com.linkedplayer.app.ui.parts.PlaylistArtwork
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.SearchField
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SongRow
import com.linkedplayer.app.ui.parts.SongRows
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.draggableSongs
import com.linkedplayer.app.ui.parts.groupColor
import com.linkedplayer.app.ui.parts.groupTagsFor
import com.linkedplayer.app.ui.parts.listMenu
import com.linkedplayer.app.ui.parts.pastHeader
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.rememberPicked
import com.linkedplayer.app.ui.parts.rememberSongDrag
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.app.ui.parts.rgb
import com.linkedplayer.app.ui.parts.scrolled
import com.linkedplayer.shared.LinkedMove
import com.linkedplayer.shared.songCount

/** "1 linked group", "3 linked groups", or nothing at all, after [before]. */
private fun linkedGroups(count: Int, before: String): String =
    when (count) { 0 -> ""; 1 -> before + "1 linked group"; else -> before + "$count linked groups" }

/** Library → Playlists: Favorite Songs, the smart ones, then your own (favorites first). */
@Composable
internal fun PlaylistsPage(page: LibraryPage) {
    val vm = page.vm
    var creating by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    if (creating) NewPlaylistDialog(page) { creating = false }

    GlassPage(scrolled = list.scrolled(), bar = {
        BackBar(page, "Playlists", list.pastTitle()) {
            IconButton(onClick = { creating = true }) {
                Icon(Icons.Filled.Add, contentDescription = "New playlist", tint = MaterialTheme.colorScheme.onBackground)
            }
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = LocalBars.current) {
            item { LargeTitle("Playlists") }
            // Favorite Songs: a playlist the star on any song adds to.
            item {
                BigRow("Favorite Songs", songCount(vm.lists.favorites.size), { page.open("favorites") }, Modifier.padding(bottom = 4.dp)) { FavoritesArtwork(64.dp) }
            }
            item {
                Column {
                    @Composable
                    fun heading(text: String, top: Dp, bottom: Dp) =
                        Text(text, fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(start = 20.dp, top = top, bottom = bottom))
                    heading("Smart playlists", top = 4.dp, bottom = 6.dp)
                    LibraryCard(page, SmartList.entries.map { CardRow("smart/${it.key}", it.title, it.icon) })
                    heading("Your playlists", top = 20.dp, bottom = 2.dp)
                }
            }
            if (vm.lists.playlists.isEmpty()) item {
                Text(
                    "Tap + to create a playlist, or long-press songs in Songs, then tap ⋯ → Add to playlist.",
                    color = Secondary, modifier = Modifier.padding(20.dp)
                )
            }
            items(vm.lists.sortedPlaylists, key = { it.id }) { p ->
                BigRow(p.name, songCount(p.songIds.size) + linkedGroups(p.groups.size, " · "), { page.open("playlist/${p.id}") }, favorite = p.favorite) {
                    PlaylistArtwork(p, 64.dp, corner = 8.dp)
                }
            }
        }
    }
}

/** A playlist in the list: a bigger cover than other rows. */
@Composable
private fun BigRow(title: String, subtitle: String, onClick: () -> Unit, modifier: Modifier = Modifier, favorite: Boolean = false, cover: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp).then(modifier), verticalAlignment = Alignment.CenterVertically) {
        cover()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            NameWithStar(title, favorite, 17, gap = 6.dp, star = 15.dp)
            Text(subtitle, fontSize = 14.sp, color = Secondary)
        }
        Chevron()
    }
}

private enum class PlaylistDialog { Edit, Groups, Missing, AddMusic, Delete }

@Composable
internal fun PlaylistPage(page: LibraryPage, playlist: Playlist) {
    val vm = page.vm
    var dialog by remember { mutableStateOf<PlaylistDialog?>(null) }
    var query by rememberSaveable(playlist.id) { mutableStateOf("") }
    val searching = query.isNotBlank()
    val songs = remember(vm.songs, playlist.songIds) { vm.songsFor(playlist.songIds) }
    // This playlist's own links win over library-wide ones.
    val tags = remember(vm.lists.groups, playlist.groups, vm.groupArt.colors, vm.settings.artColors) { groupTagsFor(vm, playlist) }
    val picked = rememberPicked()
    val shown = shownIndices(vm, songs, query)
    val rows = remember(page, songs, tags, playlist) {
        SongRows(page, songs, tags, playlist, picked, canPick = true, own = { song ->
            listOf(MenuItem("Remove from playlist", Icons.Filled.RemoveCircleOutline) { vm.lists.removeFromPlaylist(playlist.id, listOf(song.id)) })
        })
    }
    val list = rememberLazyListState()
    val drag = rememberSongDrag(list) { song, target -> vm.lists.moveInPlaylist(playlist.id, song, target) }
    val blocks = remember(songs, vm.lists.groups, playlist) { LinkedMove.blocks(songs.map { it.id }, vm.lists.groupOf(playlist)) }

    CoverPage(CoverSource.OfPlaylist(playlist), list, bar = {
        if (rows.picking) PickedBar(rows) {
            listOf(MenuItem("Remove from playlist", Icons.Filled.RemoveCircleOutline) { vm.lists.removeFromPlaylist(playlist.id, picked.toList()) })
        } else BackBar(page, playlist.name, list.pastHeader()) {
            FavoriteToggle(playlist.favorite, playlist.name) { vm.lists.toggleFavorite(playlist) }
            MoreMenu {
                val onWatch = playlist.id in vm.watch.playlistIds
                page.listMenu(songs, playlist) + listOf(
                    MenuItem("Edit name, image and description", Icons.Filled.Edit) { dialog = PlaylistDialog.Edit },
                    MenuItem("Linked groups in this playlist", Icons.Filled.Link) { dialog = PlaylistDialog.Groups },
                    MenuItem(if (onWatch) "Remove from watch" else "Copy to watch", Icons.Filled.Watch) { vm.watch.setPlaylist(playlist, !onWatch) },
                )
            }
            IconButton(onClick = { dialog = PlaylistDialog.Delete }) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete playlist", tint = MaterialTheme.colorScheme.onBackground)
            }
        }
    }) {
        item {
            // Tap the image to change it (and the name and description).
            CoverHeader(playlist.name, { Box(Modifier.bouncyClickable { dialog = PlaylistDialog.Edit }) { PlaylistArtwork(playlist, 220.dp, corner = 16.dp) } }) {
                if (playlist.description.isNotBlank()) Text(
                    playlist.description, fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp).padding(top = 4.dp)
                )
                CoverPlayRow(page, songs, playlist)
                OfflineSongs(vm, songs)
                if (songs.size >= 8) SearchField(
                    query, { query = it }, placeholder = "Search this playlist",
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                )
            }
        }
        if (songs.isEmpty()) item { EmptyNote("This playlist is empty. Tap Add Music below to fill it.") }
        // Searching, or only what can play offline: those songs, not in groups and without dragging.
        if (shown != null) {
            if (shown.isEmpty()) item { EmptyNote("No songs match \"$query\"") }
            items(shown, key = { "q" + songs[it].id }) { SongRow(rows, it, joined = false) }
        } else draggableSongs(rows, blocks, drag)
        if (!searching) {
            if (!rows.picking) item(key = "addMusic") { AddMusicRow { dialog = PlaylistDialog.AddMusic } }
        }
        // Songs the playlist names that aren't in the library any more (gone from the server, or the
        // server gave them new ids): said plainly instead of quietly hidden. Tap to remove or replace them.
        val missing = playlist.songIds.distinct().size - songs.size
        if (songs.isNotEmpty() || missing > 0) item(key = "length") {
            ListLength(songs, linkedGroups(playlist.groups.size, "\n")) {
                if (missing > 0) Text(
                    "${songCount(missing)} can't be found ›", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp).clickable { dialog = PlaylistDialog.Missing }
                )
            }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        PlaylistDialog.Edit -> EditPlaylistDialog(vm, playlist, close)
        PlaylistDialog.Groups -> PlaylistGroupsDialog(vm, playlist, close)
        PlaylistDialog.Missing -> MissingSongsDialog(vm, playlist, close)
        PlaylistDialog.AddMusic -> AddMusicDialog(vm, playlist.name, playlist.songIds, { vm.lists.addToPlaylist(playlist.id, it) }, close)
        PlaylistDialog.Delete -> ConfirmDialog(
            "Delete \"${playlist.name}\"?", "The songs stay in your library. Only the playlist (and its links) is removed.", "Delete", close,
        ) { vm.lists.deletePlaylist(playlist.id); page.back() }
        null -> {}
    }
}

/**
 * Which of a playlist's [songs] to show: those that match [query] and, offline and if chosen, can play now
 * (when none can, they all show, dimmed). Null for all of them.
 */
@Composable
private fun shownIndices(vm: AppViewModel, songs: List<Song>, query: String = ""): List<Int>? {
    val onlyPlayable = Offline.active && vm.settings.onlyPlayable
    return remember(songs, query, onlyPlayable, vm.downloads.states, Offline.cachedIds) {
        val only = onlyPlayable && songs.any(Offline::canPlay)
        if (query.isBlank() && !only) null
        else songs.indices.filter { songs[it].matches(query) && (!only || Offline.canPlay(songs[it])) }
    }
}

/** Offline, when a playlist has songs that can't play now: how many can, and a button to show only those. */
@Composable
private fun OfflineSongs(vm: AppViewModel, songs: List<Song>) {
    if (!Offline.active) return
    val playable = Offline.playable(songs).size
    if (playable == songs.size) return
    val tick = rememberTick()
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.CloudOff, contentDescription = null, tint = Secondary, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(Offline.reason, fontSize = 15.sp)
            Text(if (playable == 0) "None of these songs can play" else "$playable of ${songCount(songs.size)} can play", fontSize = 13.sp, color = Secondary)
        }
        if (playable > 0) RedTextButton(if (vm.settings.onlyPlayable) "Show all" else "Show only these", fontSize = 15) {
            tick()
            vm.settings.onlyPlayable = !vm.settings.onlyPlayable
        }
    }
}

/** A playlist's search box: every typed word is in the title, artist or album (any case). */
internal fun Song.matches(query: String): Boolean {
    val text = "$title $artist $album".lowercase()
    return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in text }
}

/** Favorite Songs' cover: a star on the accent color. */
@Composable
internal fun FavoritesArtwork(size: Dp) = IconCover(Icons.Filled.Star, size, AccentFill)

/**
 * Favorite Songs as a playlist: the star on any song adds it here (and takes it away), it can't
 * be deleted, it reorders by dragging, and Add Music favorites songs. Links made here are
 * library-wide, so they count everywhere.
 */
@Composable
internal fun FavoritesPage(page: LibraryPage) {
    val vm = page.vm
    var addingMusic by remember { mutableStateOf(false) }
    val songs = remember(vm.songs, vm.lists.favorites) { vm.songsFor(vm.lists.favorites) }
    val picked = rememberPicked()
    val shown = shownIndices(vm, songs)
    val rows = remember(page, songs) { SongRows(page, songs, picked = picked, canPick = true) }
    val list = rememberLazyListState()
    val drag = rememberSongDrag(list, vm.lists::moveFavorite)
    // Here every song moves on its own, linked or not.
    val each = remember(songs) { songs.indices.map { it..it } }

    // In the colors of its cover, the star on the accent color.
    CoverPage(CoverSource.Plain(AccentColor.rgb()), list, bar = {
        if (rows.picking) PickedBar(rows)
        else BackBar(page, "Favorite Songs", list.pastHeader(), actions = if (songs.isEmpty()) null else ({ MoreMenu { page.listMenu(songs) } }))
    }) {
        item {
            CoverHeader("Favorite Songs", { FavoritesArtwork(220.dp) }, corner = 28.dp) {
                CoverPlayRow(page, songs)
                OfflineSongs(vm, songs)
                if (songs.size >= 2) Text(
                    "Long-press songs, tap them in order, then tap ⋯ to link them. Drag the handles to reorder.",
                    fontSize = 13.sp, color = Secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 8.dp)
                )
            }
        }
        if (songs.isEmpty()) item { EmptyNote("Star songs anywhere (or tap Add Music) to keep them here.") }
        if (shown != null) {
            items(shown, key = { "q" + songs[it].id }) { SongRow(rows, it, joined = false) }
        } else draggableSongs(rows, each, drag)
        if (!rows.picking) item(key = "addMusic") { AddMusicRow { addingMusic = true } }
        if (songs.isNotEmpty()) item(key = "length") { ListLength(songs) }
    }
    if (addingMusic) AddMusicDialog(vm, "Favorite Songs", vm.lists.favorites, { ids -> vm.lists.setFavorite(vm.songsFor(ids), true) }) { addingMusic = false }
}

/** The links that only apply inside one playlist: recolor, reorder, unlink. */
@Composable
private fun PlaylistGroupsDialog(vm: AppViewModel, playlist: Playlist, onDismiss: () -> Unit) {
    DoneDialog("Linked in \"${playlist.name}\"", onDismiss) {
        if (playlist.groups.isEmpty()) Text(
            "No links in this playlist yet. Long-press songs in the playlist, tap them in order, then tap ⋯ and Link in this playlist. " +
                "These links only apply in this playlist, so the same songs can be grouped differently elsewhere.",
            fontSize = 14.sp, color = Secondary
        )
        playlist.groups.forEachIndexed { i, group -> GroupCard(vm, group, vm.groupColor(vm.lists.groups.size + i, group), playlist) }
    }
}
