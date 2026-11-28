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


// Song list pages (Favorites, smart playlists, a genre), Search and Genres.
// (Split out of LibraryUi.kt; the pages are opened through LibraryNav routes.)

// ---------------- Song list pages (Favorites, smart playlists, genres) ----------------

@Composable
internal fun SongListPage(
    vm: AppViewModel,
    controller: MediaController?,
    groupColors: Map<Long, GroupTag>,
    nav: LibraryNav,
    title: String,
    icon: ImageVector,
    songs: List<Song>,
    emptyText: String,
    rowSubtitle: ((Song) -> String)? = null,
) {
    val songIds = remember(songs) { songs.map { it.id } }
    val listState = rememberLazyListState()

    Column(Modifier.fillMaxSize()) {
        BackBar(nav, title, listState.firstVisibleItemIndex > 0) {
            if (songs.isNotEmpty()) SongMenu(listQueueActions(vm, controller, songs, nav))
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(220.dp).shadow(16.dp, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(110.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        title, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)
                    )
                    Text(songCount(songs.size), fontSize = 15.sp, color = Secondary)
                    PlayShuffleRow(vm, controller, songs, Modifier.padding(16.dp))
                }
            }
            if (songs.isEmpty()) {
                item {
                    Text(
                        emptyText, color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp)
                    )
                }
            }
            itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
                val (up, down) = joins(songIds, index, groupColors)
                Box(Modifier.animateItem()) {
                    SongRow(
                        song = song,
                        groupColor = groupColors[song.id]?.color,
                        joinTop = up,
                        joinBottom = down,
                        subtitle = rowSubtitle?.invoke(song),
                        onClick = { controller?.playList(songs, index) },
                        trailing = { SongMenu(songActions(vm, controller, nav, song)) }
                    )
                }
            }
        }
    }
}


@Composable
internal fun SmartPage(vm: AppViewModel, controller: MediaController?, groupColors: Map<Long, GroupTag>, nav: LibraryNav, kind: String) {
    val stats = vm.playStats
    when (kind) {
        "most" -> SongListPage(
            vm, controller, groupColors, nav, "Most Played", Icons.Filled.Whatshot,
            remember(vm.songs, stats) { vm.mostPlayed() },
            "Songs you play will show up here. You can also import your play counts in the Last.fm tab.",
            rowSubtitle = { "${playCount(vm.playCount(it))} · ${it.artist}" }
        )
        "recent" -> SongListPage(
            vm, controller, groupColors, nav, "Recently Played", Icons.Filled.History,
            remember(vm.songs, stats) { vm.recentlyPlayed() },
            "Songs you play will show up here."
        )
        "never" -> SongListPage(
            vm, controller, groupColors, nav, "Never Played", Icons.Filled.NewReleases,
            remember(vm.songs, stats) { vm.neverPlayed() },
            "You've played everything. Impressive."
        )
        else -> SongListPage(
            vm, controller, groupColors, nav, "Recently Added", Icons.Filled.Schedule,
            remember(vm.songs) { vm.recentlyAdded() },
            "No songs yet."
        )
    }
}

// ---------------- Search ----------------

@Composable
internal fun SearchPage(vm: AppViewModel, controller: MediaController?, groupColors: Map<Long, GroupTag>, nav: LibraryNav) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val index = remember(vm.songs) { LibrarySearch.Index(vm.songs) }
    val results = remember(query, index, vm.artists, vm.albums, vm.playlists, vm.genres) {
        LibrarySearch.search(query, index, vm.artists, vm.albums, vm.playlists, vm.genres)
    }
    val songIds = remember(results) { results.songs.map { it.id } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(
                query, { query = it },
                placeholder = "Artists, albums, songs, playlists",
                modifier = Modifier.weight(1f),
                focusRequester = focus,
            )
            RedTextButton("Cancel", onClick = nav.back)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (query.isNotBlank() && results.isEmpty) {
                item {
                    Text(
                        "No results for \"$query\"", color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp)
                    )
                }
            }
            if (results.artists.isNotEmpty()) {
                item { SearchHeader("Artists") }
                items(results.artists, key = { "artist:" + it.name }) { artist ->
                    SearchRow(
                        title = artist.name, subtitle = "Artist",
                        art = { Artwork(artist.albums.firstOrNull()?.songs?.firstOrNull()?.id, 48.dp, corner = 24.dp) }
                    ) { nav.open("artist/${artist.name}") }
                }
            }
            if (results.albums.isNotEmpty()) {
                item { SearchHeader("Albums") }
                items(results.albums, key = { "album:" + it.id }) { album ->
                    SearchRow(
                        title = album.title, subtitle = "Album · ${album.artist}",
                        art = { Artwork(album.songs.firstOrNull()?.id, 48.dp) }
                    ) { nav.open("album/${album.id}") }
                }
            }
            if (results.songs.isNotEmpty()) {
                item { SearchHeader("Songs") }
                itemsIndexed(results.songs, key = { _, s -> "song:" + s.id }) { i, song ->
                    val (up, down) = joins(songIds, i, groupColors)
                    SongRow(
                        song = song,
                        groupColor = groupColors[song.id]?.color,
                        joinTop = up, joinBottom = down,
                        onClick = { controller?.playList(results.songs, i) },
                        trailing = { SongMenu(songActions(vm, controller, nav, song)) }
                    )
                }
            }
            if (results.playlists.isNotEmpty()) {
                item { SearchHeader("Playlists") }
                items(results.playlists, key = { "playlist:" + it.id }) { p ->
                    SearchRow(
                        title = p.name, subtitle = "Playlist · ${songCount(p.songIds.size)}",
                        art = { PlaylistArtwork(p, 48.dp) }
                    ) { nav.open("playlist/${p.id}") }
                }
            }
            if (results.genres.isNotEmpty()) {
                item { SearchHeader("Genres") }
                items(results.genres, key = { "genre:" + it.name.lowercase() }) { g ->
                    SearchRow(
                        title = g.name, subtitle = "Genre · ${songCount(g.songs.size)}",
                        art = { Artwork(g.songs.firstOrNull()?.id, 48.dp) }
                    ) { nav.open("genre/${g.name}") }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SearchHeader(text: String) {
    Text(
        text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 6.dp)
    )
}

@Composable
private fun SearchRow(title: String, subtitle: String, art: @Composable () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).height(64.dp).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        art()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Secondary)
                Spacer(Modifier.width(12.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

// ---------------- Genres ----------------

@Composable
internal fun GenresPage(vm: AppViewModel, nav: LibraryNav) {
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        BackBar(nav, "Genres", listState.pastTitle())
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { LargeTitle("Genres") }
            if (vm.genres.isEmpty()) {
                item {
                    Text(
                        if (Build.VERSION.SDK_INT < 30) "Genres need Android 11 or newer."
                        else "None of your songs have a genre yet. You can add one with Edit info.",
                        color = Secondary, modifier = Modifier.padding(20.dp)
                    )
                }
            }
            items(vm.genres, key = { it.name.lowercase() }) { genre ->
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open("genre/${genre.name}") }
                        .height(64.dp).padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(genre.songs.firstOrNull()?.id, 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(genre.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(songCount(genre.songs.size), fontSize = 13.sp, color = Secondary)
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
