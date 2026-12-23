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


// The Songs page (with selecting, linking and the A–Z bar).
// (Split out of LibraryUi.kt; the pages are opened through LibraryNav routes.)

// ---------------- Songs ----------------

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SongsPage(vm: AppViewModel, controller: MediaController?, groupColors: Map<Long, GroupTag>, nav: LibraryNav) {
    val selected = remember { mutableStateListOf<Long>() }
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var artistName by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf(SourceFilter.All) }
    var pickArtist by remember { mutableStateOf(false) }

    val sorted = remember(vm.songs, vm.songSort) { Sorting.sortSongs(vm.songs, vm.songSort) }
    val filtered = remember(sorted, query, favoritesOnly, artistName, vm.favoriteIds, source, vm.downloadStates, Offline.active, Offline.cachedIds) {
        val q = query.trim()
        val key = artistName?.let { Sorting.nameKey(it) }
        sorted.filter { s ->
            (!favoritesOnly || s.id in vm.favoriteIds) && matchesArtist(s, key) && source.matches(s) && Offline.canPlay(s) &&
                (q.isEmpty() || s.title.contains(q, true) || s.artist.contains(q, true) || s.album.contains(q, true))
        }
    }
    val filteredIds = remember(filtered) { filtered.map { it.id } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // A–Z bar when the songs are in name order and there are enough of them to need it.
    val showIndex = selected.isEmpty() && vm.songSort != SongSort.RecentlyAdded && filtered.size > 30
    // Letter headers (A, B, C…) when the songs are in name order.
    val byLetter = vm.songSort != SongSort.RecentlyAdded
    val sections = remember(filtered, vm.songSort) {
        if (byLetter) letterSections(filtered) { indexLetter(if (vm.songSort == SongSort.Title) it.title else it.libraryArtist).toString() }
        else listOf(LetterSection("", 0, filtered))
    }
    val songLetters = remember(sections) { headerPositions(sections) }

    BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    GlassPage(under = false /* the letter headers stick to the top */, bar = {
        if (selected.isNotEmpty()) {
            SelectionBar(selected.size, onCancel = { selected.clear() }) {
                // In the order you tapped them (that's the order they link in).
                val byId = remember(vm.songs) { vm.songs.associateBy { it.id } }
                val picked = selected.mapNotNull { byId[it] }
                SongMenu(
                    selectionActions(vm, controller, nav, picked, onDone = { selected.clear() }, link = {
                        vm.link(selected.toList())
                    }),
                )
            }
        } else {
            BackBar(nav, "Songs", listState.pastTitle()) {
                SortFilterButton(
                    sorts = SongSort.entries, sortLabel = { it.label }, currentSort = vm.songSort, onSort = { vm.changeSongSort(it) },
                    favoritesOnly = favoritesOnly, onFavoritesOnly = { favoritesOnly = it },
                    artistName = artistName, onPickArtist = { pickArtist = true }, onClearArtist = { artistName = null },
                    source = if (vm.hasStreaming) source else null, onSource = { source = it },
                )
            }
        }
    }) {

        when {
            !vm.songsLoaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            vm.songs.isEmpty() -> CenterMessage("No music found yet. Add music to your phone, or connect a music server in the Server tab.")
            else -> Box(Modifier.fillMaxSize()) {
              LazyColumn(Modifier.fillMaxSize().padding(end = if (showIndex) 16.dp else 0.dp), state = listState, contentPadding = LocalBars.current) {
                if (selected.isEmpty()) {
                    item(key = "header") {
                        Column {
                            LargeTitle("Songs")
                            ActiveFilters(favoritesOnly, { favoritesOnly = false }, artistName, { artistName = null }, source, { source = SourceFilter.All })
                            SearchField(query, { query = it })
                            PlayShuffleRow(vm, controller, filtered, Modifier.padding(16.dp))
                        }
                    }
                    if (filtered.isEmpty()) {
                        item { Text("No songs match.", color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp)) }
                    }
                }
                for (section in sections) {
                if (section.label.isNotEmpty()) stickyHeader(key = "letter-" + section.label) { LetterHeader(section.label) }
                itemsIndexed(section.items, key = { _, s -> s.id }) { i, song ->
                    val index = section.start + i
                    val pos = selected.indexOf(song.id)
                    val (up, down) = joins(filteredIds, index, groupColors)
                    SongRow(
                        modifier = Modifier.animateItem(),
                        song = song,
                        groupColor = groupColors[song.id]?.color,
                        joinTop = up,
                        joinBottom = down,
                        selectionNumber = if (pos >= 0) pos + 1 else null,
                        onClick = {
                            if (selected.isNotEmpty()) {
                                if (pos >= 0) selected.remove(song.id) else selected.add(song.id)
                            } else {
                                controller?.playList(filtered, index)
                            }
                        },
                        onLongClick = { if (pos < 0) selected.add(song.id) },
                        trailing = if (selected.isEmpty()) {
                            { SongMenu(songActions(vm, controller, nav, song, playFromHere = { controller?.playList(filtered, index, emptyList()) })) }
                        } else null
                    )
                }
                }
            }
              if (showIndex) {
                  AlphabetIndex(songLetters, Modifier.matchParentSize().padding(LocalBars.current)) { i ->
                      scope.launch { listState.scrollToItem(i + 1) } // +1: the header
                  }
              }
            }
        }
    }

    if (pickArtist) {
        ArtistPickerDialog(vm.artists, onPick = { artistName = it?.name; pickArtist = false }, onDismiss = { pickArtist = false })
    }
}

/**
 * The ⋯ menu while songs are selected (Songs page and playlists): link them, queue them, add them
 * to a playlist, favorite them, plus any [extra] (like Remove from playlist).
 */
internal fun selectionActions(
    vm: AppViewModel,
    controller: MediaController?,
    nav: LibraryNav,
    picked: List<Song>,
    onDone: () -> Unit,
    link: () -> Unit,
    linkLabel: String = "Link",
    playlistId: String? = null,
    extra: List<Pair<String, () -> Unit>> = emptyList(),
): List<Pair<String, () -> Unit>> {
    val allFavorite = picked.isNotEmpty() && picked.all { it.id in vm.favoriteIds }
    return listOf(
        linkLabel to {
            if (picked.size < 2) vm.showSnack("Select at least 2 songs to link")
            else { link(); onDone() }
        },
        (if (playlistId != null) "Add to another playlist…" else "Add to playlist…") to { nav.addToPlaylist(picked, playlistId); onDone() },
        "Play next" to { controller?.playNext(vm.withGroups(picked, playlistId)); vm.showSnack("Playing next"); onDone() },
        "Add to queue" to { controller?.addToQueue(vm.withGroups(picked, playlistId)); vm.showSnack("Added to queue"); onDone() },
        (if (allFavorite) "Remove from Favorite Songs" else "Favorite") to { vm.setFavorite(picked, !allFavorite); onDone() },
    ).let { it.take(1) + extra + it.drop(1) } // Link, then the page's own (Remove from playlist), then the rest
}

/** Top bar while songs are selected: Cancel, the count, and actions. */
@Composable
internal fun SelectionBar(count: Int, onCancel: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(TOP_BAR).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onCancel, modifier = Modifier.height(44.dp).glass(CircleShape)) {
            Text("Cancel", color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp)
        }
        Text(
            "$count selected", Modifier.weight(1f), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold, fontSize = 16.sp
        )
        Row(Modifier.height(44.dp).glass(CircleShape), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
internal fun AddToPlaylistDialog(
    playlists: List<Playlist>,
    onPick: (String) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                playlists.forEach { p ->
                    Text(
                        p.name,
                        Modifier.fillMaxWidth().clickable { onPick(p.id) }.padding(vertical = 12.dp),
                        fontSize = 17.sp
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("New playlist name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { RedTextButton("Create", enabled = newName.isNotBlank()) { onCreate(newName) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}

@Composable
internal fun NewPlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist") },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it },
                placeholder = { Text("Road trip") }, singleLine = true
            )
        },
        confirmButton = { RedTextButton("Create", enabled = name.isNotBlank()) { onCreate(name) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}

@Composable
internal fun FavoriteToggle(on: Boolean, label: String, onToggle: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onToggle() }) {
        Icon(
            if (on) Icons.Filled.Star else Icons.Filled.StarBorder,
            contentDescription = if (on) "Remove $label from favorites" else "Add $label to favorites",
            tint = LocalBarTint.current ?: MaterialTheme.colorScheme.primary
        )
    }
}
