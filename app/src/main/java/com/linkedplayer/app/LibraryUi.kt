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


// ---------------- Library navigation ----------------
//
// The Library tab keeps a small stack of pages, like Apple Music:
// Library > Artists > an artist > an album. Routes are plain strings so they survive rotation.

/** What every library page can ask the Library tab to do. */
internal class LibraryNav(
    val open: (String) -> Unit,
    val back: () -> Unit,
    val backLabel: String,
    val editSong: (Song) -> Unit,
    val editAlbum: (Album) -> Unit,
    val editArtwork: (Album) -> Unit,
    val saveTags: (List<Pair<Song, TagEdit>>) -> Unit = {},
    /** Opens the playlist picker for [songs]; [except] is a playlist to leave out (the one you're in). */
    val addToPlaylist: (songs: List<Song>, except: String?) -> Unit = { _, _ -> },
)

internal fun findArtist(vm: AppViewModel, name: String): Artist? =
    vm.artists.firstOrNull { Sorting.nameKey(it.name) == Sorting.nameKey(name) }

private fun routeTitle(vm: AppViewModel, route: String?): String = when {
    route == null -> "Library"
    route == "songs" -> "Songs"
    route == "artists" -> "Artists"
    route == "albums" -> "Albums"
    route == "playlists" -> "Playlists"
    route == "favorites" -> "Favorite Songs"
    route == "search" -> "Search"
    route == "linked" -> "Linked"
    route == "missing" -> "Missing Info"
    route == "duplicates" -> "Duplicates"
    route == "downloaded" -> "Downloaded"
    route == "downloaded/artists" -> "Downloaded Artists"
    route == "downloaded/albums" -> "Downloaded Albums"
    route == "downloaded/songs" -> "Downloaded Songs"
    route.startsWith("suggest/") -> "Suggest Info"
    route == "smart/most" -> "Most Played"
    route == "smart/recent" -> "Recently Played"
    route == "smart/never" -> "Never Played"
    route == "smart/added" -> "Recently Added"
    route.startsWith("artist/") -> route.removePrefix("artist/")
    route.startsWith("album/") ->
        vm.albums.firstOrNull { it.id.toString() == route.removePrefix("album/") }?.title ?: "Album"
    route.startsWith("playlist/") ->
        vm.playlists.firstOrNull { it.id == route.removePrefix("playlist/") }?.name ?: "Playlist"
    else -> "Library"
}

@Composable
internal fun LibraryScreen(vm: AppViewModel, controller: MediaController?, groupColors: Map<Long, GroupTag>, reselect: Int = 0) {
    var stack by rememberSaveable { mutableStateOf(listOf<String>()) }
    // Each page's state (scroll position, search text…) is kept while deeper pages are open, so Back
    // returns to where you were; a page you leave by going back forgets it.
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    fun goBack() { pageStates.removeState(pageKey(stack)); stack = stack.dropLast(1) }
    OnTabReselect(reselect) { stack.indices.forEach { pageStates.removeState(pageKey(stack.take(it + 1))) }; stack = emptyList() }
    var editingSong by remember { mutableStateOf<Song?>(null) }
    var editingAlbum by remember { mutableStateOf<Album?>(null) }
    var editingArtwork by remember { mutableStateOf<Album?>(null) }
    var addingToPlaylist by remember { mutableStateOf<Pair<List<Song>, String?>?>(null) }
    val saveTags = rememberTagSaver(vm)

    BackHandler(enabled = stack.isNotEmpty()) { goBack() }
    // Pages asked for from elsewhere, like tapping the album or artist in Now Playing.
    LaunchedEffect(vm.libraryRequest) {
        val route = vm.libraryRequest ?: return@LaunchedEffect
        if (stack.lastOrNull() != route) stack = stack + route
        vm.libraryRequestHandled()
    }

    fun navFor(pages: List<String>) = LibraryNav(
        open = { stack = stack + it },
        back = { goBack() },
        backLabel = routeTitle(vm, pages.getOrNull(pages.size - 2)),
        editSong = { editingSong = it },
        editAlbum = { editingAlbum = it },
        editArtwork = { editingArtwork = it },
        saveTags = saveTags,
        addToPlaylist = { songs, except -> addingToPlaylist = songs to except },
    )

    Box(Modifier.fillMaxSize()) {
        // Pages slide in from the right going deeper, and back out to the right going back.
        AnimatedContent(
            targetState = stack,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState.size >= initialState.size) {
                    (slideInHorizontally(tween(320)) { it } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { -it / 4 } + fadeOut(tween(200)))
                } else {
                    (slideInHorizontally(tween(320)) { -it / 4 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { it } + fadeOut(tween(200)))
                }
            },
            label = "libraryPages"
        ) { pages ->
            val route = pages.lastOrNull()
            val nav = navFor(pages)
            pageStates.SaveableStateProvider(pageKey(pages)) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                when {
                    route == null -> LibraryHome(vm, nav)
                    route == "songs" -> SongsPage(vm, controller, groupColors, nav)
                    route == "artists" -> ArtistsPage(vm, nav)
                    route == "albums" -> AlbumsPage(vm, nav)
                    route == "playlists" -> PlaylistsPage(vm, nav)
                    route == "favorites" -> FavoritesPage(vm, controller, groupColors, nav)
                    route == "downloaded" -> DownloadedPage(vm, nav)
                    route == "downloaded/artists" -> DownloadedArtistsPage(vm, nav)
                    route == "downloaded/albums" -> DownloadedAlbumsPage(vm, nav)
                    route == "downloaded/songs" -> SongListPage(
                        vm, controller, groupColors, nav, "Downloaded Songs", Icons.Outlined.ArrowCircleDown,
                        remember(vm.songs, vm.downloadStates) { Sorting.sortSongs(vm.songs.filter { vm.isDownloaded(it) }, SongSort.Title) },
                        NOTHING_DOWNLOADED
                    )
                    route == "search" -> SearchPage(vm, controller, groupColors, nav)
                    route == "missing" -> MissingInfoPage(vm, controller, groupColors, nav)
                    route == "duplicates" -> DuplicatesPage(vm, controller, groupColors, nav)
                    route.startsWith("suggest/") -> SuggestPage(vm, nav, route.removePrefix("suggest/"))
                    route == "linked" -> GlassPage(bar = { BackBar(nav) }, under = false) { LinkedScreen(vm) }
                    route.startsWith("smart/") -> SmartPage(vm, controller, groupColors, nav, route.removePrefix("smart/"))
                    route.startsWith("artist/") -> {
                        val artist = findArtist(vm, route.removePrefix("artist/"))
                        if (artist != null) ArtistPage(controller, vm, artist, nav)
                        else LaunchedEffect(route) { nav.back() } // gone, e.g. renamed by an edit
                    }
                    route.startsWith("album/") -> {
                        val album = vm.albums.firstOrNull { it.id.toString() == route.removePrefix("album/") }
                        if (album != null) AlbumPage(vm, controller, album, groupColors, nav)
                        else LaunchedEffect(route) { nav.back() }
                    }
                    route.startsWith("playlist/") -> {
                        val playlist = vm.playlists.firstOrNull { it.id == route.removePrefix("playlist/") }
                        if (playlist != null) PlaylistPage(vm, controller, playlist, groupColors, nav)
                        else LaunchedEffect(route) { nav.back() }
                    }
                }
            }
            }
        }
        // Saving tags: a bar over the page, just under the phone's status bar.
        if (vm.savingTags) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = LocalBars.current.calculateTopPadding()))
    }

    editingSong?.let { song ->
        EditSongDialog(
            song = song,
            onDismiss = { editingSong = null },
            onSave = { edit -> editingSong = null; saveTags(listOf(song to edit)) }
        )
    }
    editingAlbum?.let { album ->
        EditAlbumDialog(
            album = album,
            onDismiss = { editingAlbum = null },
            onSave = { edit -> editingAlbum = null; saveTags(album.songs.map { it to edit }) }
        )
    }
    addingToPlaylist?.let { (songs, except) ->
        AddToPlaylistDialog(
            playlists = vm.sortedPlaylists.filter { it.id != except },
            onPick = { id -> vm.addToPlaylist(id, songs.map { it.id }); addingToPlaylist = null },
            onCreate = { name -> vm.createPlaylist(name, songs.map { it.id }); addingToPlaylist = null },
            onDismiss = { addingToPlaylist = null },
        )
    }
    editingArtwork?.let { album ->
        ArtworkDialog(
            album = album,
            onDismiss = { editingArtwork = null },
            onSave = { art ->
                editingArtwork = null
                val edit = TagEdit(artwork = art.jpeg, artworkWidth = art.width, artworkHeight = art.height)
                saveTags(album.songs.map { it to edit })
            }
        )
    }
}

/** Top bar of a library sub-page: a round back button on the left, optional actions on the right. */
@Composable
internal fun BackBar(
    nav: LibraryNav,
    title: String? = null,
    showTitle: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) = GlassBar(nav.back, nav.backLabel, title, showTitle, actions)

/**
 * A page's floating top bar (inside a [GlassPage]): a round glass back button, the page's title
 * once its big one has scrolled away ([showTitle]), and its [actions] together in a glass capsule.
 */
@Composable
internal fun GlassBar(
    back: () -> Unit,
    backLabel: String,
    title: String? = null,
    showTitle: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().height(TOP_BAR).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.glassCircle()) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Back to $backLabel",
                tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(28.dp)
            )
        }
        // Between the buttons, however many there are, so a long title never runs under them.
        Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(
                visible = showTitle && title != null,
                enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 3 },
                exit = fadeOut(tween(150)),
            ) {
                Text(
                    title.orEmpty(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (actions != null) Row(
            Modifier.height(44.dp).glass(CircleShape), verticalAlignment = Alignment.CenterVertically, content = actions
        ) else Spacer(Modifier.width(44.dp)) // keeps the title in the middle
    }
}

/** True once a list has moved at all: the page then fades out behind its floating top bar. */
@Composable
internal fun LazyListState.scrolled(): Boolean {
    val state = this
    return remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 8 } }.value
}

@Composable
internal fun LazyGridState.scrolled(): Boolean {
    val state = this
    return remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 8 } }.value
}

/** True once a list has scrolled past its big title. */
@Composable
internal fun LazyListState.pastTitle(): Boolean {
    val state = this
    return remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 120 } }.value
}

@Composable
internal fun LazyGridState.pastTitle(): Boolean {
    val state = this
    return remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 120 } }.value
}

// ---------------- Library home ----------------

@Composable
private fun LibraryHome(vm: AppViewModel, nav: LibraryNav) {
    var showCreate by remember { mutableStateOf(false) }
    if (showCreate) {
        NewPlaylistDialog(onDismiss = { showCreate = false }) { name ->
            showCreate = false
            nav.open("playlist/" + vm.createPlaylist(name))
        }
    }
    val entries = listOf(
        Triple("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
        Triple("artists", "Artists", Icons.Filled.Mic),
        Triple("albums", "Albums", Icons.Filled.Album),
        Triple("songs", "Songs", Icons.Filled.MusicNote),
    ) + (if (vm.hasStreaming) listOf(Triple("downloaded", "Downloaded", Icons.Outlined.ArrowCircleDown)) else emptyList()) + listOf(
        Triple("linked", "Linked", Icons.Filled.Link),
        Triple("missing", "Missing Info", Icons.Filled.ErrorOutline),
        Triple("duplicates", "Duplicates", Icons.Filled.ContentCopy),
    )
    val bars = LocalBars.current
    LazyColumn(
        Modifier.fillMaxSize().padding(top = bars.calculateTopPadding()),
        contentPadding = PaddingValues(bottom = bars.calculateBottomPadding())
    ) {
        item {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LargeTitle("Library") }
                IconButton(onClick = { showCreate = true }, modifier = Modifier.padding(top = 8.dp, end = 16.dp).size(44.dp).clearGlass(CircleShape)) {
                    Icon(Icons.Filled.Add, contentDescription = "New playlist", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(26.dp))
                }
            }
        }
        if (Offline.active) {
            item {
                val ctx = LocalContext.current
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                        .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (Offline.noNetwork) "Offline: no connection, showing songs you have" else "Offline mode: showing songs you have",
                        fontSize = 14.sp, modifier = Modifier.weight(1f)
                    )
                    if (Offline.manual && !Offline.noNetwork) RedTextButton("Turn off", fontSize = 14) { Offline.changeManual(ctx, false) }
                }
            }
        }
        // Search has its own button beside the tabs.
        itemsIndexed(entries) { i, (route, label, icon) ->
            LibraryRow(label, icon, first = i == 0, last = i == entries.lastIndex) { nav.open(route) }
        }
        val recent = vm.albums.sortedByDescending { a -> a.songs.maxOfOrNull { it.dateAdded } ?: 0L }.take(12)
        if (recent.isNotEmpty()) {
            item {
                Column {
                Text(
                    "Recently added", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 20.dp, top = 28.dp, bottom = 10.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(recent, key = { it.id }) { album ->
                        Column(Modifier.width(150.dp).bouncyClickable { nav.open("album/${album.id}") }) {
                            Artwork(album.songs.firstOrNull()?.id, 150.dp, corner = 14.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(album.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(album.artist, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

/** One row of a menu card; [first] and [last] round the card's corners. */
@Composable
internal fun LibraryRow(label: String, icon: ImageVector, first: Boolean = false, last: Boolean = false, onClick: () -> Unit) {
    val top = if (first) 22.dp else 0.dp
    val bottom = if (last) 22.dp else 0.dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).height(52.dp).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                Spacer(Modifier.width(12.dp))
            }
            if (!last) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** The key a page's saved state is kept under: its whole path, so the same page at two depths stays apart. */
internal fun pageKey(pages: List<String>): String = pages.joinToString("\n")
