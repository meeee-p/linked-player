package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The "+ Add Music" row at the bottom of a playlist, like Apple Music. */
@Composable
internal fun AddMusicRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).clickable(onClick = onClick).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text("Add Music", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
    }
}

/** Pages inside the Add Music picker, like the Library tab: "artists", "album/<id>", … */
private fun pickerTitle(vm: AppViewModel, route: String?): String = when {
    route == null -> "Library"
    route == "artists" -> "Artists"
    route == "albums" -> "Albums"
    route == "songs" -> "Songs"
    route == "playlists" -> "Playlists"
    route == "favorites" -> "Favorite Songs"
    route == "downloaded" -> "Downloaded"
    route == "recent" -> "Recently Added"
    route.startsWith("artist/") -> route.removePrefix("artist/")
    route.startsWith("album/") -> vm.albums.firstOrNull { it.id.toString() == route.removePrefix("album/") }?.title ?: "Album"
    route.startsWith("playlist/") -> vm.playlists.firstOrNull { it.id == route.removePrefix("playlist/") }?.name ?: "Playlist"
    else -> "Library"
}

/**
 * Picks songs to add to [playlist], laid out like Apple Music's "Add to" sheet: a search bar,
 * then Library pages (Artists, Albums, Songs, …) to browse. Songs already in the playlist show
 * as added. Nothing changes until the ✓ button.
 */
@Composable
internal fun AddMusicDialog(vm: AppViewModel, playlist: Playlist, onDismiss: () -> Unit) =
    AddMusicDialog(vm, playlist.name, playlist.songIds, { vm.addToPlaylist(playlist.id, it) }, onDismiss)

/** Add Music for any song list: [name] in the title, [inList] already there, [onAdd] adds the picked songs. */
@Composable
internal fun AddMusicDialog(vm: AppViewModel, name: String, inList: List<Long>, onAdd: (List<Long>) -> Unit, onDismiss: () -> Unit) {
    val playlist = Playlist(id = "", name = name, songIds = inList)
    val haptic = LocalHapticFeedback.current
    var stack by remember { mutableStateOf(listOf<String>()) }
    var query by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<Long>() }
    val pickedSet by remember { derivedStateOf { picked.toSet() } }
    val already = remember(playlist.songIds) { playlist.songIds.toSet() }

    // Searching: the index is built once, in the background, and each search runs off the main
    // thread a moment after you stop typing, so typing stays smooth on a big library.
    val index by produceState<LibrarySearch.Index?>(null, vm.songs) {
        value = withContext(Dispatchers.Default) { LibrarySearch.Index(vm.songs) }
    }
    var results by remember { mutableStateOf<LibrarySearch.Results?>(null) }
    LaunchedEffect(query, index) {
        val idx = index
        if (query.isBlank() || idx == null) { results = null; return@LaunchedEffect }
        delay(150)
        results = withContext(Dispatchers.Default) {
            LibrarySearch.search(query, idx, vm.artists, vm.albums, emptyList(), emptyList())
        }
    }

    fun toggle(ids: List<Long>) {
        val addable = ids.filter { it !in already }
        if (addable.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (addable.all { it in pickedSet }) picked.removeAll(addable.toSet())
        else addable.forEach { if (it !in pickedSet) picked.add(it) }
    }
    fun stateOf(ids: List<Long>): PickState {
        val addable = ids.filter { it !in already }
        return when {
            addable.isEmpty() -> PickState.Added
            addable.all { it in pickedSet } -> PickState.Picked
            else -> PickState.None
        }
    }
    fun open(route: String) { stack = stack + route }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler(enabled = stack.isNotEmpty() || query.isNotEmpty()) {
            if (query.isNotEmpty()) query = "" else stack = stack.dropLast(1)
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // ✕   Add to "Name"   ✓
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RoundButton(onClick = onDismiss, filled = false) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel", modifier = Modifier.size(24.dp))
                    }
                    Text(
                        "Add to “${playlist.name}”", fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                    )
                    RoundButton(
                        onClick = { onAdd(picked.toList()); onDismiss() },
                        filled = true, enabled = picked.isNotEmpty(),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Add ${songCount(picked.size)}", tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                }
                SearchField(query, { query = it }, placeholder = "Artists, albums, songs")
                Spacer(Modifier.height(4.dp))

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (query.isNotBlank()) {
                        SearchResultsList(results, stateOf = ::stateOf, onToggle = ::toggle, onOpen = { route -> query = ""; open(route) })
                    } else {
                        AnimatedContent(
                            targetState = stack,
                            transitionSpec = {
                                if (targetState.size >= initialState.size) {
                                    (slideInHorizontally(tween(320)) { it } + fadeIn(tween(320))) togetherWith
                                        (slideOutHorizontally(tween(320)) { -it / 4 } + fadeOut(tween(200)))
                                } else {
                                    (slideInHorizontally(tween(320)) { -it / 4 } + fadeIn(tween(320))) togetherWith
                                        (slideOutHorizontally(tween(320)) { it } + fadeOut(tween(200)))
                                }
                            },
                            label = "addMusicPages"
                        ) { pages ->
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                                PickerPage(
                                    vm, pages.lastOrNull(),
                                    backLabel = if (pages.isEmpty()) null else pickerTitle(vm, pages.getOrNull(pages.size - 2)),
                                    onBack = { stack = stack.dropLast(1) },
                                    onOpen = ::open, stateOf = ::stateOf, onToggle = ::toggle,
                                )
                            }
                        }
                    }
                }
                AnimatedVisibility(picked.isNotEmpty()) {
                    Text(
                        "${songCount(picked.size)} selected" +
                            " · tap ✓ to add them to the end",
                        fontSize = 13.sp, color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

/** A round header button: gray with a ✕, or the accent color with a ✓. */
@Composable
private fun RoundButton(onClick: () -> Unit, filled: Boolean, enabled: Boolean = true, content: @Composable () -> Unit) {
    val alpha by animateFloatAsState(if (enabled) 1f else 0.35f, label = "roundButton")
    Box(
        Modifier.size(44.dp).alpha(alpha).clip(CircleShape)
            .background(if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .bouncyClickable { if (enabled) onClick() },
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
private fun PickerPage(
    vm: AppViewModel,
    route: String?,
    backLabel: String?,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    stateOf: (List<Long>) -> PickState,
    onToggle: (List<Long>) -> Unit,
) {
    // Lists are worked out once per page, not on every frame.
    val songs: List<Song>? = remember(route, vm.songs, vm.favorites, vm.downloadStates) {
        when {
            route == "songs" -> Sorting.sortSongs(vm.songs, SongSort.Title)
            route == "favorites" -> vm.songsFor(vm.favorites)
            route == "downloaded" -> vm.songs.filter { vm.isDownloaded(it) }
            route == "recent" -> vm.recentlyAdded()
            route != null && route.startsWith("album/") ->
                vm.albums.firstOrNull { it.id.toString() == route.removePrefix("album/") }?.songs
            route != null && route.startsWith("playlist/") ->
                vm.playlists.firstOrNull { it.id == route.removePrefix("playlist/") }?.let { vm.songsFor(it.songIds) }
            else -> null
        }
    }
    val artist = remember(route, vm.artists) { route?.takeIf { it.startsWith("artist/") }?.let { findArtist(vm, it.removePrefix("artist/")) } }

    LazyColumn(Modifier.fillMaxSize()) {
        if (backLabel != null) {
            item(key = "back") {
                Row(
                    Modifier.clickable(onClick = onBack).padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(backLabel, color = MaterialTheme.colorScheme.primary, fontSize = 17.sp)
                }
            }
        }
        item(key = "title") { LargeTitle(pickerTitle(vm, route)) }

        when {
            route == null -> {
                val rows = buildList {
                    add(Triple("artists", "Artists", Icons.Filled.Mic))
                    add(Triple("albums", "Albums", Icons.Filled.Album))
                    add(Triple("songs", "Songs", Icons.Filled.MusicNote))
                    add(Triple("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic))
                    add(Triple("favorites", "Favorite Songs", Icons.Filled.Star))
                    if (vm.downloadStates.values.any { it == Downloads.State.Done }) {
                        add(Triple("downloaded", "Downloaded", Icons.Filled.DownloadForOffline))
                    }
                    add(Triple("recent", "Recently Added", Icons.Filled.Schedule))
                }
                itemsIndexed(rows, key = { _, row -> row.first }) { i, (r, label, icon) ->
                    LibraryRow(label, icon, first = i == 0, last = i == rows.lastIndex) { onOpen(r) }
                }
            }
            route == "artists" -> items(vm.artists, key = { Sorting.nameKey(it.name) }) { a ->
                NavRow(a.albums.firstOrNull()?.songs?.firstOrNull()?.id, round = true, title = a.name, subtitle = null) { onOpen("artist/${a.name}") }
            }
            route == "albums" -> {
                val albums = vm.albums
                items(albums, key = { it.id }) { a ->
                    NavRow(a.songs.firstOrNull()?.id, round = false, title = a.title, subtitle = a.artist) { onOpen("album/${a.id}") }
                }
            }
            route == "playlists" -> items(vm.sortedPlaylists, key = { it.id }) { p ->
                NavRow(p.songIds.firstOrNull(), round = false, title = p.name, subtitle = songCount(p.songIds.size), playlist = p) { onOpen("playlist/${p.id}") }
            }
            artist != null -> {
                item(key = "albumsHeader") { SectionLabel("Albums") }
                items(artist.albums, key = { "a" + it.id }) { a ->
                    NavRow(a.songs.firstOrNull()?.id, round = false, title = a.title, subtitle = if (a.year > 0) "${a.year}" else null) { onOpen("album/${a.id}") }
                }
                item(key = "songsHeader") { SectionLabel("Songs") }
                val ids = artist.songs.map { it.id }
                item(key = "addAll") { AddAllRow(ids.size, stateOf(ids)) { onToggle(ids) } }
                items(artist.songs, key = { "s" + it.id }) { s -> SongPickRow(s, stateOf(listOf(s.id))) { onToggle(listOf(s.id)) } }
            }
            songs != null -> {
                if (songs.isEmpty()) {
                    item { Text("Nothing here yet.", color = Secondary, modifier = Modifier.padding(20.dp)) }
                } else {
                    val ids = songs.map { it.id }
                    // A whole album or playlist in one tap; the big Songs list doesn't get one.
                    if (route != "songs") item(key = "addAll") { AddAllRow(ids.size, stateOf(ids)) { onToggle(ids) } }
                    items(songs, key = { it.id }) { s -> SongPickRow(s, stateOf(listOf(s.id))) { onToggle(listOf(s.id)) } }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SearchResultsList(
    results: LibrarySearch.Results?,
    stateOf: (List<Long>) -> PickState,
    onToggle: (List<Long>) -> Unit,
    onOpen: (String) -> Unit,
) {
    if (results == null) {
        Box(Modifier.fillMaxSize().padding(top = 32.dp), contentAlignment = Alignment.TopCenter) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (results.songs.isEmpty() && results.albums.isEmpty() && results.artists.isEmpty()) {
            item { Text("No results.", color = Secondary, modifier = Modifier.padding(20.dp)) }
        }
        if (results.songs.isNotEmpty()) {
            item(key = "songsHeader") { SectionLabel("Songs") }
            items(results.songs, key = { "s" + it.id }) { s -> SongPickRow(s, stateOf(listOf(s.id))) { onToggle(listOf(s.id)) } }
        }
        if (results.albums.isNotEmpty()) {
            item(key = "albumsHeader") { SectionLabel("Albums") }
            items(results.albums, key = { "a" + it.id }) { a ->
                NavRow(a.songs.firstOrNull()?.id, round = false, title = a.title, subtitle = a.artist) { onOpen("album/${a.id}") }
            }
        }
        if (results.artists.isNotEmpty()) {
            item(key = "artistsHeader") { SectionLabel("Artists") }
            items(results.artists, key = { "r" + Sorting.nameKey(it.name) }) { a ->
                NavRow(a.albums.firstOrNull()?.songs?.firstOrNull()?.id, round = true, title = a.name, subtitle = null) { onOpen("artist/${a.name}") }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp))
}

/** A row that opens a page (artist, album, playlist), with a chevron. */
@Composable
private fun NavRow(artSongId: Long?, round: Boolean, title: String, subtitle: String?, playlist: Playlist? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).clickable(onClick = onClick).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (playlist != null) PlaylistArtwork(playlist, 48.dp) else Artwork(artSongId, 48.dp, corner = if (round) 24.dp else 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
    }
}

@Composable
private fun SongPickRow(song: Song, state: PickState, onClick: () -> Unit) =
    PickRow(song.id, round = false, title = song.title, subtitle = "${song.artist} · ${song.album}", state = state, onClick = onClick)

/** "Add all N songs" at the top of an album, playlist or artist. */
@Composable
private fun AddAllRow(count: Int, state: PickState, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).clickable(enabled = state != PickState.Added, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            when (state) {
                PickState.Added -> "All songs are in the playlist"
                PickState.Picked -> "Unselect all"
                PickState.None -> if (count == 1) "Add the song" else "Add all $count songs"
            },
            color = if (state == PickState.Added) Secondary else MaterialTheme.colorScheme.primary,
            fontSize = 16.sp, modifier = Modifier.weight(1f)
        )
        PickIcon(state)
    }
}

private enum class PickState { None, Picked, Added }

@Composable
private fun PickIcon(state: PickState) {
    Icon(
        when (state) {
            PickState.None -> Icons.Filled.AddCircleOutline
            else -> Icons.Filled.CheckCircle
        },
        contentDescription = when (state) { PickState.None -> "Add"; PickState.Picked -> "Selected"; PickState.Added -> "Already added" },
        tint = when (state) {
            PickState.None, PickState.Picked -> MaterialTheme.colorScheme.primary
            PickState.Added -> Secondary.copy(alpha = 0.5f)
        },
        modifier = Modifier.size(26.dp)
    )
}

@Composable
private fun PickRow(artSongId: Long?, round: Boolean, title: String, subtitle: String, state: PickState, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).clickable(enabled = state != PickState.Added, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(artSongId, 48.dp, corner = if (round) 24.dp else 6.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (state == PickState.Added) Secondary else Color.Unspecified)
            Text(if (state == PickState.Added) "Already in playlist" else subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PickIcon(state)
    }
}
