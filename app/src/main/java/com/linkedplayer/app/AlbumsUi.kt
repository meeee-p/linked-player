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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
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


// Artists and albums: the Artists and Albums pages, an artist's page, an album's page, and the Downloaded pages.
// (Split out of LibraryUi.kt; the pages are opened through LibraryNav routes.)

// ---------------- Artists ----------------

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ArtistsPage(vm: AppViewModel, nav: LibraryNav) {
    val listState = rememberLazyListState()
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    val shown = remember(vm.artists, favoritesOnly, vm.favoriteArtistKeys, Offline.active, Offline.cachedIds) {
        (if (favoritesOnly) vm.artists.filter { vm.isFavorite(it) } else vm.artists)
            .filter { a -> !Offline.active || a.songs.any { Offline.canPlay(it) } }
    }
    val scope = rememberCoroutineScope()
    val showIndex = shown.size > 20
    val sections = remember(shown) { letterSections(shown) { indexLetter(it.name).toString() } }
    val artistLetters = remember(sections) { headerPositions(sections) }
    GlassPage(
        under = false, // the letter headers stick to the top
        bar = {
            BackBar(nav, "Artists", listState.pastTitle()) {
                SortFilterButton<String>(
                    sorts = emptyList(), sortLabel = { it }, currentSort = null, onSort = {},
                    favoritesOnly = favoritesOnly, onFavoritesOnly = { favoritesOnly = it },
                )
            }
        }
    ) {
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = if (showIndex) 16.dp else 0.dp), state = listState, contentPadding = LocalBars.current) {
            item {
                Column {
                    LargeTitle("Artists")
                    ActiveFilters(favoritesOnly, { favoritesOnly = false }, null, {})
                }
            }
            if (shown.isEmpty()) {
                item {
                    Text(
                        if (favoritesOnly) "No favorite artists yet. Tap the star on an artist's page." else "No artists yet.",
                        color = Secondary, modifier = Modifier.padding(20.dp)
                    )
                }
            }
            for (section in sections) {
            stickyHeader(key = "letter-" + section.label) { LetterHeader(section.label) }
            items(section.items, key = { Sorting.nameKey(it.name) }) { artist ->
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open("artist/${artist.name}") }
                        .height(64.dp).padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(artist.albums.firstOrNull()?.songs?.firstOrNull()?.id, 48.dp, corner = 24.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            // Name and star share the space; the arrow always sits at the right edge.
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    artist.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (vm.isFavorite(artist)) {
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                                }
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                            Spacer(Modifier.width(12.dp))
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            }
        }
        if (showIndex) {
            AlphabetIndex(artistLetters, Modifier.matchParentSize().padding(LocalBars.current)) { i ->
                scope.launch { listState.scrollToItem(i + 1) } // +1: the header
            }
        }
        }
    }
}

@Composable
internal fun ArtistPage(controller: MediaController?, vm: AppViewModel, artist: Artist, nav: LibraryNav) {
    val gridState = rememberLazyGridState()
    GlassPage(
        scrolled = gridState.scrolled(),
        bar = {
            BackBar(nav, artist.name, gridState.pastTitle()) {
                FavoriteToggle(vm.isFavorite(artist), artist.name) { vm.toggleFavorite(artist) }
                SongMenu(listQueueActions(vm, controller, artist.songs, nav))
            }
        }
    ) {
        AlbumGrid(
            vm = vm,
            state = gridState,
            albums = remember(artist) { artist.albums.sortedByDescending { it.year } },
            subtitle = { if (it.year > 0) it.year.toString() else "" },
            onOpen = { nav.open("album/${it.id}") },
            header = {
                // The name centered over a big round picture, then the albums as large covers.
                Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.shadow(12.dp, CircleShape)) {
                        Artwork(artist.albums.firstOrNull()?.songs?.firstOrNull()?.id, 150.dp, corner = 75.dp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(artist.name, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Text(
                        (if (artist.albums.size == 1) "1 album" else "${artist.albums.size} albums") + " · " + songCount(artist.songs.size),
                        fontSize = 14.sp, color = Secondary
                    )
                    PlayShuffleRow(vm, controller, artist.songs, Modifier.padding(top = 8.dp, bottom = 12.dp))
                }
            }
        )
    }
}

// ---------------- Albums ----------------

@Composable
internal fun AlbumsPage(vm: AppViewModel, nav: LibraryNav) {
    val gridState = rememberLazyGridState()
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var artistName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickArtist by remember { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf(SourceFilter.All) }
    val shown = remember(vm.albums, vm.albumSort, favoritesOnly, artistName, vm.favoriteAlbumIds, source, vm.downloadStates, Offline.active, Offline.cachedIds) {
        val key = artistName?.let { Sorting.nameKey(it) }
        Sorting.sortAlbums(vm.albums, vm.albumSort).filter { a ->
            (!favoritesOnly || a.id in vm.favoriteAlbumIds) && (key == null || Sorting.nameKey(a.artist) == key) &&
                a.songs.any { source.matches(it) && Offline.canPlay(it) }
        }
    }
    val scope = rememberCoroutineScope()
    // A–Z by artist, when albums are sorted by artist.
    val showIndex = vm.albumSort == AlbumSort.Artist && shown.size > 20
    val sections = remember(shown, vm.albumSort) {
        when (vm.albumSort) {
            AlbumSort.Artist -> letterSections(shown) { indexLetter(it.artist).toString() }
            AlbumSort.YearNewest, AlbumSort.YearOldest -> letterSections(shown) { if (it.year > 0) it.year.toString() else "Unknown year" }
            else -> listOf(LetterSection("", 0, shown))
        }
    }
    val albumLetters = remember(sections) { headerPositions(sections) }
    GlassPage(
        scrolled = gridState.scrolled(),
        bar = { BackBar(nav, "Albums", gridState.pastTitle()) {
            SortFilterButton(
                sorts = AlbumSort.entries, sortLabel = { it.label }, currentSort = vm.albumSort, onSort = { vm.changeAlbumSort(it) },
                favoritesOnly = favoritesOnly, onFavoritesOnly = { favoritesOnly = it },
                artistName = artistName, onPickArtist = { pickArtist = true }, onClearArtist = { artistName = null },
                source = if (vm.hasStreaming) source else null, onSource = { source = it },
            )
        } }
    ) {
        Box(Modifier.fillMaxSize()) {
                AlbumGrid(
            modifier = Modifier.padding(end = if (showIndex) 12.dp else 0.dp),
            vm = vm,
            state = gridState,
            albums = shown,
            sections = sections,
            subtitle = { a ->
                when (vm.albumSort) {
                    AlbumSort.YearNewest, AlbumSort.YearOldest -> listOfNotNull(a.year.takeIf { it > 0 }?.toString(), a.artist).joinToString(" · ")
                    else -> a.artist
                }
            },
            onOpen = { nav.open("album/${it.id}") },
            header = {
                Column {
                    LargeTitle("Albums", horizontal = 4.dp)
                    ActiveFilters(favoritesOnly, { favoritesOnly = false }, artistName, { artistName = null }, source, { source = SourceFilter.All })
                    if (shown.isEmpty()) Text("No albums match.", color = Secondary, modifier = Modifier.padding(vertical = 16.dp))
                }
            }
        )
        if (showIndex) {
            AlphabetIndex(albumLetters, Modifier.matchParentSize().padding(LocalBars.current)) { i ->
                scope.launch { gridState.scrollToItem(i + 1) } // +1: the header
            }
        }
        }
    }
    if (pickArtist) {
        ArtistPickerDialog(vm.artists, onPick = { artistName = it?.name; pickArtist = false }, onDismiss = { pickArtist = false })
    }
}

@Composable
private fun AlbumGrid(
    vm: AppViewModel,
    state: LazyGridState,
    albums: List<Album>,
    subtitle: (Album) -> String,
    sections: List<LetterSection<Album>>? = null,
    onOpen: (Album) -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = state,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = LocalBars.current.calculateTopPadding(), bottom = LocalBars.current.calculateBottomPadding() + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { header() }
        if (sections == null) {
            items(albums.size, key = { albums[it].id }) { i -> AlbumCell(vm, albums[i], subtitle, onOpen) }
        } else for (section in sections) {
            if (section.label.isNotEmpty()) {
                item(key = "letter-" + section.label, span = { GridItemSpan(maxLineSpan) }) {
                    LetterHeader(section.label, Modifier.padding(start = 0.dp).offset(x = (-16).dp))
                }
            }
            items(section.items.size, key = { section.items[it].id }) { i -> AlbumCell(vm, section.items[i], subtitle, onOpen) }
        }
    }
}

/** One album in a two-column grid: cover (with favorite and source marks), title, subtitle. */
@Composable
private fun AlbumCell(vm: AppViewModel, album: Album, subtitle: (Album) -> String, onOpen: (Album) -> Unit, modifier: Modifier = Modifier) {
            Column(modifier.fillMaxWidth().bouncyClickable { onOpen(album) }) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    Artwork(album.songs.firstOrNull()?.id, maxWidth, corner = 14.dp)
                    if (vm.isFavorite(album)) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Star, contentDescription = "Favorite", tint = Color.White, modifier = Modifier.size(15.dp))
                        }
                    }
                    val where = albumSource(album)
                    if (where != null) {
                        Box(
                            Modifier.align(Alignment.TopStart).padding(6.dp).size(24.dp).clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (where == SongSource.Streaming) Icons.Outlined.Cloud else Icons.Filled.DownloadDone,
                                contentDescription = where.label, tint = Color.White, modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(album.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle(album), fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
}

// ---------------- Downloaded ----------------

internal const val NOTHING_DOWNLOADED =
    "Nothing downloaded yet. Download songs or albums from your server with the ⋯ menu, " +
        "or the download button on an album, to play them without a connection."

/** Albums with downloaded songs, newest download first. */
private fun downloadedAlbums(vm: AppViewModel): List<Album> =
    vm.albums.mapNotNull { a ->
        val newest = a.songs.filter { vm.isDownloaded(it) }.maxOfOrNull { Downloads.orderOf(it.id) } ?: return@mapNotNull null
        a to newest
    }.sortedByDescending { it.second }.map { it.first }

/**
 * Like Apple Music's Downloaded page: Artists, Albums and Songs (only what's downloaded from your
 * server), then the albums you downloaded most recently.
 */
@Composable
internal fun DownloadedPage(vm: AppViewModel, nav: LibraryNav) {
    val gridState = rememberLazyGridState()
    val recent = remember(vm.albums, vm.downloadStates) { downloadedAlbums(vm).take(24) }
    GlassPage(scrolled = gridState.scrolled(), bar = { BackBar(nav, "Downloaded", showTitle = true) }) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = LocalBars.current.calculateTopPadding(), bottom = LocalBars.current.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    LibraryRow("Artists", Icons.Filled.Mic, first = true) { nav.open("downloaded/artists") }
                    LibraryRow("Albums", Icons.Filled.Album) { nav.open("downloaded/albums") }
                    LibraryRow("Songs", Icons.Filled.MusicNote, last = true) { nav.open("downloaded/songs") }
                }
            }
            if (recent.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        NOTHING_DOWNLOADED,
                        color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                    )
                }
            } else {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Recently Downloaded", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, top = 20.dp)
                    )
                }
                items(recent.size, key = { recent[it].id }) { i ->
                    // Two columns with the usual 16 dp edges and a 16 dp gap between them.
                    val left = i % 2 == 0
                    AlbumCell(
                        vm, recent[i], subtitle = { it.artist }, onOpen = { nav.open("album/${it.id}") },
                        modifier = Modifier.padding(start = if (left) 16.dp else 8.dp, end = if (left) 8.dp else 16.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun DownloadedAlbumsPage(vm: AppViewModel, nav: LibraryNav) {
    val gridState = rememberLazyGridState()
    val shown = remember(vm.albums, vm.albumSort, vm.downloadStates) {
        Sorting.sortAlbums(vm.albums, vm.albumSort).filter { a -> a.songs.any { vm.isDownloaded(it) } }
    }
    GlassPage(scrolled = gridState.scrolled(), bar = { BackBar(nav, "Downloaded Albums", gridState.pastTitle()) }) {
        AlbumGrid(
            vm = vm, state = gridState, albums = shown,
            subtitle = { a ->
                val n = a.songs.count { vm.isDownloaded(it) }
                if (n == a.songs.size) a.artist else "${a.artist} · $n of ${a.songs.size} downloaded"
            },
            onOpen = { nav.open("album/${it.id}") },
            header = {
                Column {
                    LargeTitle("Downloaded Albums", horizontal = 4.dp)
                    if (shown.isEmpty()) Text("No downloaded albums yet.", color = Secondary, modifier = Modifier.padding(vertical = 16.dp))
                }
            }
        )
    }
}

@Composable
internal fun DownloadedArtistsPage(vm: AppViewModel, nav: LibraryNav) {
    val listState = rememberLazyListState()
    val shown = remember(vm.artists, vm.downloadStates) {
        vm.artists.mapNotNull { a -> a.songs.count { vm.isDownloaded(it) }.takeIf { it > 0 }?.let { a to it } }
    }
    GlassPage(scrolled = listState.scrolled(), bar = { BackBar(nav, "Downloaded Artists", listState.pastTitle()) }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item { LargeTitle("Downloaded Artists") }
            if (shown.isEmpty()) item { Text("No downloaded artists yet.", color = Secondary, modifier = Modifier.padding(20.dp)) }
            items(shown, key = { Sorting.nameKey(it.first.name) }) { (artist, count) ->
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open("artist/${artist.name}") }.height(64.dp).padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(artist.albums.firstOrNull()?.songs?.firstOrNull()?.id, 48.dp, corner = 24.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(artist.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(songCount(count), fontSize = 13.sp, color = Secondary)
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                            Spacer(Modifier.width(12.dp))
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AlbumPage(
    vm: AppViewModel,
    controller: MediaController?,
    album: Album,
    groupColors: Map<Long, GroupTag>,
    nav: LibraryNav,
) {
    val ids = remember(album) { album.songs.map { it.id } }
    val listState = rememberLazyListState()
    // The cover's colors fill the top of the page and scroll away with it.
    val wash = rememberWash(album.songs.firstOrNull()?.id, isDark)
    val page = MaterialTheme.colorScheme.background
    GlassPage(
        scrolled = listState.scrolled(),
        behind = {
            ColorWash(
                wash,
                Modifier.fillMaxWidth().height(480.dp)
                    .graphicsLayer {
                        val gone = listState.firstVisibleItemIndex > 0
                        translationY = if (gone) 0f else -listState.firstVisibleItemScrollOffset.toFloat()
                        alpha = if (gone) 0f else 1f
                    }
                    .drawWithContent {
                        drawContent()
                        drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.55f to page.copy(alpha = 0.15f), 1f to page))
                    }
            )
        },
        bar = {
            BackBar(nav, album.title, listState.firstVisibleItemIndex > 0) {
                IconButton(onClick = { nav.addToPlaylist(album.songs, null) }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add album to a playlist", tint = MaterialTheme.colorScheme.onBackground)
                }
                FavoriteToggle(vm.isFavorite(album), album.title) { vm.toggleFavorite(album) }
                SongMenu(
                    listQueueActions(vm, controller, album.songs, nav) +
                        if (album.songs.any { RemoteLibrary.isRemote(it.id) }) emptyList() else listOf(
                            "Edit album info" to { nav.editAlbum(album) },
                            "Suggest missing info" to { nav.open("suggest/album:${album.id}") },
                            "Add or change artwork" to { nav.editArtwork(album) },
                        )
                )
            }
        }
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.shadow(16.dp, RoundedCornerShape(16.dp))) {
                        Artwork(album.songs.firstOrNull()?.id, 240.dp, corner = 16.dp)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        album.title, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)
                    )
                    // On the cover's colors, so not in the accent (a red artist on a red cover).
                    Text(
                        album.artist, fontSize = 20.sp, color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 24.dp).clickable { nav.open("artist/${album.artist}") }
                    )
                    album.year.takeIf { it > 0 }?.let { Text(it.toString(), fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)) }
                    PlayShuffleRow(vm, controller, album.songs, Modifier.padding(16.dp), showDownload = true)
                }
            }
            itemsIndexed(album.songs, key = { _, s -> s.id }) { index, song ->
                val (up, down) = joins(ids, index, groupColors)
                SongRow(
                    song = song,
                    groupColor = groupColors[song.id]?.color,
                    joinTop = up,
                    joinBottom = down,
                    trackNumber = song.trackNumber,
                    // The artist only shows when it isn't the album's own (a guest, a compilation).
                    subtitle = if (Sorting.nameKey(song.artist) != Sorting.nameKey(album.artist)) song.artist else "",
                    onClick = { controller?.playList(album.songs, index) },
                    trailing = {
                        SongMenu(songActions(vm, controller, nav, song, onAlbumPage = true, playFromHere = { controller?.playList(album.songs, index, emptyList()) }))
                    }
                )
            }
            // Song count and total length at the bottom, as on playlists (and Apple Music).
            item(key = "length") {
                Text(
                    playlistLengthText(album.songs), fontSize = 14.sp, color = Secondary,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 32.dp)
                )
            }
        }
    }
}
