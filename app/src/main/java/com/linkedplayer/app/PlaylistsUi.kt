package com.linkedplayer.app

import com.linkedplayer.shared.playCount
import com.linkedplayer.shared.songCount
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.shadow
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import sh.calvin.reorderable.ReorderableItem
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController


// Playlists: the list of playlists, a playlist's page and its own links.
// (Split out of LibraryUi.kt; the pages are opened through LibraryNav routes.)

// ---------------- Playlists ----------------

@Composable
internal fun PlaylistsPage(vm: AppViewModel, nav: LibraryNav) {
    var showCreate by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    GlassPage(
        scrolled = listState.scrolled(),
        bar = {
            BackBar(nav, "Playlists", listState.pastTitle()) {
                IconButton(onClick = { showCreate = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "New playlist", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item { LargeTitle("Playlists") }
            // Favorite Songs: a playlist the star on any song adds to.
            item {
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open("favorites") }.padding(start = 16.dp, top = 6.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FavoritesArtwork(64.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Favorite Songs", fontSize = 17.sp)
                        Text(songCount(vm.favorites.size), fontSize = 14.sp, color = Secondary)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                    Spacer(Modifier.width(12.dp))
                }
            }
            item {
                Column {
                    Text(
                        "Smart playlists", fontSize = 13.sp, color = Secondary,
                        modifier = Modifier.padding(start = 20.dp, top = 4.dp, bottom = 6.dp)
                    )
                    LibraryRow("Most Played", Icons.Filled.Whatshot, first = true) { nav.open("smart/most") }
                    LibraryRow("Recently Played", Icons.Filled.History) { nav.open("smart/recent") }
                    LibraryRow("Never Played", Icons.Filled.NewReleases) { nav.open("smart/never") }
                    LibraryRow("Recently Added", Icons.Filled.Schedule, last = true) { nav.open("smart/added") }
                    Text(
                        "Your playlists", fontSize = 13.sp, color = Secondary,
                        modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 2.dp)
                    )
                }
            }
            if (vm.playlists.isEmpty()) {
                item {
                    Text(
                        "Tap + to create a playlist, or long-press songs in Songs, then tap ⋯ → Add to playlist.",
                        color = Secondary, modifier = Modifier.padding(20.dp)
                    )
                }
            }
            // Favorite playlists come first.
            items(vm.sortedPlaylists, key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open("playlist/${p.id}") }
                        .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PlaylistArtwork(p, 64.dp, corner = 8.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (p.favorite) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                            }
                        }
                        val links = when (p.groups.size) { 0 -> ""; 1 -> " · 1 linked group"; else -> " · ${p.groups.size} linked groups" }
                        Text("${songCount(p.songIds.size)}$links", fontSize = 14.sp, color = Secondary)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                    Spacer(Modifier.width(12.dp))
                }
            }
        }
    }

    if (showCreate) {
        NewPlaylistDialog(onDismiss = { showCreate = false }) { name ->
            showCreate = false
            nav.open("playlist/" + vm.createPlaylist(name))
        }
    }
}

@Composable
internal fun PlaylistPage(
    vm: AppViewModel,
    controller: MediaController?,
    playlist: Playlist,
    @Suppress("UNUSED_PARAMETER") libraryGroupColors: Map<Long, GroupTag>,
    nav: LibraryNav,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var showGroups by remember { mutableStateOf(false) }
    var addingMusic by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var showMissing by remember { mutableStateOf(false) }
    var query by rememberSaveable(playlist.id) { mutableStateOf("") }
    val selected = remember { mutableStateListOf<Long>() }
    val songs = remember(vm.songs, playlist.songIds) { vm.songsFor(playlist.songIds) }
    // The search box: only matching songs show (title, artist or album); dragging is off meanwhile.
    val found = remember(songs, query) { if (query.isBlank()) emptyList() else songs.filter { it.matches(query) } }
    val songIds = remember(songs) { songs.map { it.id } }
    // This playlist's own links win over library-wide ones.
    val groupColors = remember(vm.groups, playlist.groups, vm.groupArtColors, vm.artColorsEnabled) { groupTagsFor(vm, playlist) }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val reorderState = rememberReorderableLazyListState(listState, scrollThresholdPadding = barsWithTop()) { from, to ->
        val fromId = from.key as? Long
        val toId = to.key as? Long
        if (fromId != null && toId != null) {
            vm.movePlaylistSong(playlist.id, fromId, toId)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    // Linked songs sitting together are one row block in the list, so a group is dragged as one
    // piece (smoothly, with one handle on its first song) and other groups are passed whole.
    val groupOf = remember(vm.groups, playlist) { vm.playlistGroupOf(playlist) }
    val blocks = remember(songIds, groupOf) { LinkedMove.blocks(songIds, groupOf) }

    BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    // The whole page is in its cover's colors, like an album's.
    val look = rememberCoverLook(CoverSource.OfPlaylist(playlist))
    CoverThemed(look) {
    GlassPage(scrolled = listState.scrolled(), behind = { CoverBackground(look) }, bar = {
        if (selected.isNotEmpty()) {
            SelectionBar(selected.size, onCancel = { selected.clear() }) {
                val byId = remember(songs) { songs.associateBy { it.id } }
                val picked = selected.mapNotNull { byId[it] }
                SongMenu(
                    selectionActions(
                        vm, controller, nav, picked, onDone = { selected.clear() },
                        link = { vm.link(selected.toList(), playlist.id) },
                        linkLabel = "Link in this playlist",
                        playlistId = playlist.id,
                        extra = listOf("Remove from playlist" to {
                            vm.removeFromPlaylist(playlist.id, selected.toList())
                            selected.clear()
                        }),
                    ),
                )
            }
        } else {
            BackBar(nav, playlist.name, listState.firstVisibleItemIndex > 0) {
                FavoriteToggle(playlist.favorite, playlist.name) { vm.toggleFavorite(playlist) }
                SongMenu(
                    listQueueActions(vm, controller, songs, nav, except = playlist.id) +
                        listOf(
                            "Edit name, image and description" to { editing = true },
                            "Linked groups in this playlist" to { showGroups = true },
                            (if (playlist.id in vm.watch.playlistIds) "Remove from watch" else "Copy to watch") to {
                                vm.watch.setPlaylist(playlist, playlist.id !in vm.watch.playlistIds)
                            },
                        )
                )
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete playlist", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Tap the image to change it (and the name and description).
                    Box(Modifier.shadow(16.dp, RoundedCornerShape(16.dp)).bouncyClickable { editing = true }) {
                        PlaylistArtwork(playlist, 220.dp, corner = 16.dp)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        playlist.name, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)
                    )
                    if (playlist.description.isNotBlank()) {
                        Text(
                            playlist.description, fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp).padding(top = 4.dp)
                        )
                    }
                    CoverPlayRow(vm, controller, songs, Modifier.padding(16.dp), playlist = playlist)
                    if (songs.size >= 8) {
                        SearchField(query, { query = it }, placeholder = "Search this playlist", modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                    }
                }
            }
            if (query.isNotBlank()) {
                if (found.isEmpty()) item {
                    Text("No songs match \"$query\"", color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
                }
                items(found, key = { "q" + it.id }) { song ->
                    SongRow(
                        song = song,
                        groupColor = groupColors[song.id]?.color,
                        onClick = {
                            controller?.playList(songs, songs.indexOf(song), playlist.groups.map { it.songIds } + LinkedStart.libraryGroups)
                            QueueShuffle.fromPlaylist(playlist.id)
                        },
                        trailing = {
                            SongMenu(songActions(vm, controller, nav, song, extra = listOf("Remove from playlist" to { vm.removeFromPlaylist(playlist.id, song.id) }), playlist = playlist))
                        },
                    )
                }
            }
            if (songs.isEmpty()) {
                item {
                    Text(
                        "This playlist is empty. Tap Add Music below to fill it.",
                        color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp)
                    )
                }
            }
            if (query.isBlank()) items(blocks, key = { songIds[it.first] }) { block ->
                ReorderableItem(reorderState, key = songIds[block.first]) { dragging ->
                    val lift by animateDpAsState(if (dragging) 10.dp else 0.dp, label = "lift")
                    val scale by androidx.compose.animation.core.animateFloatAsState(if (dragging) 1.02f else 1f, label = "scale")
                    Surface(
                        shadowElevation = lift, color = rowColor(lift),
                        modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
                    ) {
                      Column {
                        for (index in block) {
                        val song = songs[index]
                        val (up, down) = joins(songIds, index, groupColors)
                        val pos = selected.indexOf(song.id)
                        SongRow(
                            song = song,
                            swipePlaylist = playlist,
                            groupColor = groupColors[song.id]?.color,
                            joinTop = up,
                            joinBottom = down,
                            selectionNumber = if (pos >= 0) pos + 1 else null,
                            onClick = {
                                if (DragGuard.blocks()) {
                                    // Just let go of a drag: not a tap.
                                } else if (selected.isNotEmpty()) {
                                    if (pos >= 0) selected.remove(song.id) else selected.add(song.id)
                                } else {
                                    controller?.playList(songs, index, playlist.groups.map { it.songIds } + LinkedStart.libraryGroups)
                                    QueueShuffle.fromPlaylist(playlist.id)
                                }
                            },
                            onLongClick = { if (pos < 0) selected.add(song.id) },
                            trailing = if (selected.isNotEmpty()) null else {
                                {
                                    SongMenu(
                                        songActions(
                                            vm, controller, nav, song,
                                            extra = listOf("Remove from playlist" to { vm.removeFromPlaylist(playlist.id, song.id) }),
                                            playlist = playlist,
                                            playFromHere = {
                                                controller?.playList(songs, index, emptyList())
                                                QueueShuffle.fromPlaylist(playlist.id)
                                            },
                                        )
                                    )
                                    // One handle per linked group, on its first song: the group moves as one.
                                    // The other songs keep the handle's place, without the icon, so a
                                    // touch there drags the group too instead of playing the song.
                                    DragHandle(
                                        description = if (block.count() > 1) "Drag to reorder the linked songs" else "Drag to reorder",
                                        tint = Secondary,
                                        visible = index == block.first,
                                        onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    )
                                }
                            }
                        )
                        }
                      }
                    }
                }
            }
            // Add Music, like Apple Music.
            if (selected.isEmpty() && query.isBlank()) {
                item(key = "addMusic") { AddMusicRow { addingMusic = true } }
            }
            // Song count and total length at the bottom, like Apple Music.
            // Songs the playlist names that aren't in the library any more (gone from the server,
            // or the server gave them new ids): said plainly instead of quietly hidden.
            val missing = playlist.songIds.distinct().size - songs.size
            if (songs.isNotEmpty() || missing > 0) {
                item(key = "length") {
                    val links = when (playlist.groups.size) {
                        0 -> ""
                        1 -> "\n1 linked group"
                        else -> "\n${playlist.groups.size} linked groups"
                    }
                    Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 32.dp)) {
                        Text(playlistLengthText(songs) + links, fontSize = 14.sp, color = Secondary)
                        // Tap to see what they were, and remove or replace them.
                        if (missing > 0) {
                            Text(
                                "${songCount(missing)} can't be found ›", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp).clickable { showMissing = true }
                            )
                        }
                    }
                }
            }
        }
    }
    }

    if (showGroups) PlaylistGroupsDialog(vm, playlist) { showGroups = false }
    if (editing) EditPlaylistDialog(vm, playlist) { editing = false }
    if (showMissing) MissingSongsDialog(vm, playlist) { showMissing = false }
    if (addingMusic) AddMusicDialog(vm, playlist) { addingMusic = false }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${playlist.name}\"?") },
            text = { Text("The songs stay in your library. Only the playlist (and its links) is removed.") },
            confirmButton = {
                RedTextButton("Delete") { confirmDelete = false; vm.deletePlaylist(playlist.id); nav.back() }
            },
            dismissButton = { RedTextButton("Cancel") { confirmDelete = false } }
        )
    }
}

/** A row's background: clear, so the page's colors show, and solid while it's being dragged over other rows. */
@Composable
private fun rowColor(lift: androidx.compose.ui.unit.Dp): Color = if (lift > 0.dp) MaterialTheme.colorScheme.background else Color.Transparent

/** Favorite Songs' cover: a star on the accent color. */
@Composable
internal fun FavoritesArtwork(size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size / 8)).background(AccentFill),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Filled.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(size / 2))
    }
}

/**
 * Favorite Songs as a playlist: the star on any song adds it here (and takes it away), it can't
 * be deleted, it reorders by dragging, and Add Music favorites songs. Links made here are
 * library-wide, so they count everywhere.
 */
@Composable
internal fun FavoritesPage(vm: AppViewModel, controller: MediaController?, groupColors: Map<Long, GroupTag>, nav: LibraryNav) {
    var addingMusic by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    val songs = remember(vm.songs, vm.favorites) { vm.songsFor(vm.favorites) }
    val songIds = remember(songs) { songs.map { it.id } }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val reorderState = rememberReorderableLazyListState(listState, scrollThresholdPadding = barsWithTop()) { from, to ->
        val fromId = from.key as? Long
        val toId = to.key as? Long
        if (fromId != null && toId != null) {
            vm.moveFavorite(fromId, toId)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    // In the colors of its cover, the star on the accent color.
    val look = rememberCoverLook(CoverSource.Plain(AccentColor.rgb()))
    CoverThemed(look) {
    GlassPage(scrolled = listState.scrolled(), behind = { CoverBackground(look) }, bar = {
        if (selected.isNotEmpty()) {
            SelectionBar(selected.size, onCancel = { selected.clear() }) {
                val byId = remember(songs) { songs.associateBy { it.id } }
                val picked = selected.mapNotNull { byId[it] }
                SongMenu(
                    selectionActions(
                        vm, controller, nav, picked, onDone = { selected.clear() },
                        link = { vm.link(selected.toList()) },
                    ),
                )
            }
        } else {
            BackBar(
                nav, "Favorite Songs", listState.firstVisibleItemIndex > 0,
                actions = if (songs.isEmpty()) null else ({ SongMenu(listQueueActions(vm, controller, songs, nav)) })
            )
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.shadow(16.dp, RoundedCornerShape(10.dp))) { FavoritesArtwork(220.dp) }
                    Spacer(Modifier.height(14.dp))
                    Text("Favorite Songs", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    CoverPlayRow(vm, controller, songs, Modifier.padding(16.dp))
                    if (songs.size >= 2) {
                        Text(
                            "Long-press songs, tap them in order, then tap ⋯ to link them. Drag the handles to reorder.",
                            fontSize = 13.sp, color = Secondary, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 8.dp)
                        )
                    }
                }
            }
            if (songs.isEmpty()) {
                item {
                    Text(
                        "Star songs anywhere (or tap Add Music) to keep them here.",
                        color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp)
                    )
                }
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
                val (up, down) = joins(songIds, index, groupColors)
                val pos = selected.indexOf(song.id)
                ReorderableItem(reorderState, key = song.id) { dragging ->
                    val lift by animateDpAsState(if (dragging) 8.dp else 0.dp, label = "lift")
                    Surface(shadowElevation = lift, color = rowColor(lift)) {
                        SongRow(
                            song = song,
                            groupColor = groupColors[song.id]?.color,
                            joinTop = up,
                            joinBottom = down,
                            selectionNumber = if (pos >= 0) pos + 1 else null,
                            onClick = {
                                if (DragGuard.blocks()) {
                                    // Just let go of a drag: not a tap.
                                } else if (selected.isNotEmpty()) {
                                    if (pos >= 0) selected.remove(song.id) else selected.add(song.id)
                                } else controller?.playList(songs, index)
                            },
                            onLongClick = { if (pos < 0) selected.add(song.id) },
                            trailing = if (selected.isNotEmpty()) null else {
                                {
                                    SongMenu(songActions(vm, controller, nav, song, playFromHere = { controller?.playList(songs, index, emptyList()) }))
                                    DragHandle("Drag to reorder", Secondary)
                                }
                            }
                        )
                    }
                }
            }
            if (selected.isEmpty()) item(key = "addMusic") { AddMusicRow { addingMusic = true } }
            if (songs.isNotEmpty()) item(key = "length") {
                Text(playlistLengthText(songs), fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 32.dp))
            }
        }
    }
    }
    if (addingMusic) {
        AddMusicDialog(vm, "Favorite Songs", vm.favorites, { ids -> vm.setFavorite(vm.songsFor(ids), true) }) { addingMusic = false }
    }
}

/** The links that only apply inside one playlist: recolor, reorder, unlink. */
@Composable
private fun PlaylistGroupsDialog(vm: AppViewModel, playlist: Playlist, onDismiss: () -> Unit) {
    val byId = remember(vm.songs) { vm.songs.associateBy { it.id } }
    val current = vm.playlists.firstOrNull { it.id == playlist.id } ?: playlist
    var picking by remember { mutableStateOf<LinkGroup?>(null) }
    var renaming by remember { mutableStateOf<LinkGroup?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Linked in \"${current.name}\"") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (current.groups.isEmpty()) {
                    Text(
                        "No links in this playlist yet. Long-press songs in the playlist, tap them in order, then tap ⋯ and Link in this playlist. " +
                            "These links only apply in this playlist, so the same songs can be grouped differently elsewhere.",
                        fontSize = 14.sp, color = Secondary
                    )
                }
                current.groups.forEachIndexed { i, group ->
                    GroupCard(vm, group, groupColor(vm, vm.groups.size + i, group), byId, current.id, { renaming = group }) { picking = group }
                }
            }
        },
        confirmButton = { RedTextButton("Done", onClick = onDismiss) }
    )
    renaming?.let { group -> RenameGroupDialog(vm, group, current.id, byId) { renaming = null } }
    picking?.let { group ->
        GroupColorPickerDialog(
            current = group.color,
            songIds = group.songIds,
            onPick = { color -> vm.setGroupColor(group.id, color, current.id); picking = null },
            onDismiss = { picking = null }
        )
    }
}

/** A playlist's search box: every typed word is in the title, artist or album (any case). */
internal fun Song.matches(query: String): Boolean {
    val text = "$title $artist $album".lowercase()
    return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in text }
}
