package com.linkedplayer.desktop

import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight

import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------------- Recently Added ----------------

@Composable
fun RecentPage() {
    val albums = remember(App.albums, Offline.active) { App.albums.filter { a -> a.songs.any(Offline::canPlay) }.sortedByDescending { it.created }.take(60) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Recently Added")
        if (App.songs.isEmpty()) {
            Text(
                if (App.server == null && App.localSongs.isEmpty()) "Connect your music server on the Server page, or choose your music folders in Settings → Library."
                else "Loading your library…",
                color = Secondary, modifier = Modifier.padding(20.dp)
            )
        }
        AlbumGrid(albums, showYear = false)
    }
}

@Composable
fun AlbumGrid(albums: List<Album>, showYear: Boolean, header: (@Composable () -> Unit)? = null, sections: List<Pair<String, List<IndexedValue<Album>>>>? = null) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(180.dp),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (header != null) item(span = { GridItemSpan(maxLineSpan) }) { header() }
        if (sections == null) items(albums, key = { it.id }) { AlbumTile(it, showYear) }
        else for ((label, list) in sections) {
            if (label.isNotEmpty()) item(key = "h-$label", span = { GridItemSpan(maxLineSpan) }) {
                Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Secondary, modifier = Modifier.padding(top = 6.dp))
            }
            items(list, key = { it.value.id }) { AlbumTile(it.value, showYear) }
        }
    }
}

@Composable
fun AlbumTile(a: Album, showYear: Boolean) {
    ContextMenuArea(items = { listMenu(a.songs) + ContextMenuItem(if (App.isFavorite(a)) "Unfavorite Album" else "Favorite Album") { App.toggleFavorite(a) } }) {
        Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { Nav.open(Route.AlbumPage(a.id)) }) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                Artwork(a.songs.firstOrNull(), maxWidth, 8.dp, pixels = 400)
                if (App.isFavorite(a)) Icon(Icons.Filled.Star, null, tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(a.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (showYear) (if (a.year > 0) "${a.year}" else " ") else a.artist, fontSize = 12.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------- Songs ----------------

enum class Where(val label: String) { All("Everything"), Local("On This PC"), Server("From the Server") }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongsPage() {
    var favoritesOnly by remember { mutableStateOf(false) }
    var where by remember { mutableStateOf(Where.All) }
    var artist by remember { mutableStateOf<String?>(null) }
    val selection = remember { Selection() }
    val base = remember(App.songs, App.songSort, favoritesOnly, App.favoriteIds, Offline.active, Downloads.states.size) {
        App.sortSongs(Offline.playable(if (favoritesOnly) App.favoriteSongs else App.songs), App.songSort)
    }
    val list = remember(base, where, artist) {
        val placed = when (where) { Where.All -> base; Where.Local -> base.filter { it.isLocal }; Where.Server -> base.filter { !it.isLocal } }
        artist?.let { a -> placed.filter { nameKey(it.libraryArtist) == nameKey(a) || nameKey(it.artist) == nameKey(a) } } ?: placed
    }
    val sections = remember(list, App.songSort) {
        if (App.songSort == SongSort.Recent) listOf("" to list.withIndex().toList())
        else letterSections(list) { indexLetter(if (App.songSort == SongSort.Title) it.title else it.libraryArtist) }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Songs", songCount(list.size)) {
            SortMenu(SongSort.entries, App.songSort, { it.label }, App::changeSongSort)
            FilterChip(favoritesOnly, onClick = { favoritesOnly = !favoritesOnly }, label = { Text("Favorites") }, leadingIcon = { Icon(Icons.Filled.Star, null, modifier = Modifier.size(16.dp)) })
            Spacer(Modifier.width(8.dp))
            ArtistFilter(artist) { artist = it }
            if (App.localSongs.isNotEmpty() && App.server != null) {
                Spacer(Modifier.width(8.dp))
                SortMenu(Where.entries, where, { it.label }, { where = it })
            }
        }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { PlayShuffle(list) }
        LazyColumn(Modifier.weight(1f)) {
            for ((label, items) in sections) {
                if (label.isNotEmpty()) stickyHeader(key = "h-$label") { LetterHeader(label) }
                items(items, key = { it.value.id }) { (i, s) -> SongRow(s, i, list, selection, onPlay = { Player.play(list, i) }) }
            }
        }
        SelectionBar(selection, list)
    }
}

/** Songs → one artist: a button showing the artist (or All Artists) and a searchable list. */
@Composable
private fun ArtistFilter(current: String?, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val names = remember(App.songs) { App.songs.map { it.libraryArtist }.filter { it.isNotBlank() }.distinctBy { nameKey(it) }.sortedBy { nameKey(it) } }
    val shown = remember(names, query) { names.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }.take(300) }
    Box {
        if (current == null) TextButton(onClick = { open = true }) { Text("All Artists"); Icon(Icons.Filled.ArrowDropDown, null) }
        else InputChip(true, onClick = { onPick(null) }, label = { Text(current, maxLines = 1) }, trailingIcon = { Icon(Icons.Filled.Close, "All artists", Modifier.size(16.dp)) })
        DropdownMenu(open, onDismissRequest = { open = false; query = "" }, modifier = Modifier.heightIn(max = 480.dp).width(280.dp)) {
            OutlinedTextField(query, { query = it }, placeholder = { Text("Find an artist") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
            shown.forEach { a -> DropdownMenuItem(text = { Text(a, maxLines = 1) }, onClick = { open = false; query = ""; onPick(a) }) }
        }
    }
}

@Composable
fun <T> SortMenu(options: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(label(current)); Icon(Icons.Filled.ArrowDropDown, null) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { o ->
                DropdownMenuItem(text = { Text(label(o)) }, onClick = { open = false; onPick(o) }, trailingIcon = { if (o == current) Icon(Icons.Filled.Check, null) })
            }
        }
    }
}

// ---------------- Albums ----------------

@Composable
fun AlbumsPage() {
    var favoritesOnly by remember { mutableStateOf(false) }
    val list = remember(App.albums, App.albumSort, favoritesOnly, App.state.favoriteAlbums, Offline.active, Downloads.states.size) {
        App.sortAlbums((if (favoritesOnly) App.albums.filter { App.isFavorite(it) } else App.albums).filter { a -> a.songs.any(Offline::canPlay) }, App.albumSort)
    }
    val sections = remember(list, App.albumSort) {
        when (App.albumSort) {
            AlbumSort.Artist -> letterSections(list) { indexLetter(it.artist) }
            AlbumSort.Newest, AlbumSort.Oldest -> letterSections(list) { if (it.year > 0) "${it.year}" else "Unknown Year" }
            AlbumSort.Recent -> listOf("" to list.withIndex().toList())
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Albums", if (list.size == 1) "1 album" else "${list.size} albums") {
            SortMenu(AlbumSort.entries, App.albumSort, { it.label }, App::changeAlbumSort)
            FilterChip(favoritesOnly, onClick = { favoritesOnly = !favoritesOnly }, label = { Text("Favorites") }, leadingIcon = { Icon(Icons.Filled.Star, null, modifier = Modifier.size(16.dp)) })
        }
        AlbumGrid(list, showYear = false, sections = sections)
    }
}

// ---------------- Artists ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArtistsPage() {
    var favoritesOnly by remember { mutableStateOf(false) }
    val list = remember(App.artists, favoritesOnly, App.state.favoriteArtists, Offline.active, Downloads.states.size) {
        (if (favoritesOnly) App.artists.filter { App.isFavorite(it) } else App.artists).filter { a -> a.songs.any(Offline::canPlay) }
    }
    val sections = remember(list) { letterSections(list) { indexLetter(it.name) } }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Artists", "${list.size} artists") {
            FilterChip(favoritesOnly, onClick = { favoritesOnly = !favoritesOnly }, label = { Text("Favorites") }, leadingIcon = { Icon(Icons.Filled.Star, null, modifier = Modifier.size(16.dp)) })
        }
        LazyColumn(Modifier.fillMaxSize()) {
            for ((label, items) in sections) {
                stickyHeader(key = "h-$label") { LetterHeader(label) }
                items(items, key = { "a-" + nameKey(it.value.name) }) { (_, a) ->
                    ContextMenuArea(items = { listMenu(a.songs) + ContextMenuItem(if (App.isFavorite(a)) "Unfavorite Artist" else "Favorite Artist") { App.toggleFavorite(a) } }) {
                        Row(Modifier.fillMaxWidth().clickable { Nav.open(Route.ArtistPage(a.name)) }.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Artwork(a.songs.firstOrNull(), 44.dp, 22.dp, pixels = 120)
                            Spacer(Modifier.width(12.dp))
                            Text(a.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (App.isFavorite(a)) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Star, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp)) }
                        }
                    }
                }
            }
        }
    }
}

/** An artist: the name centered over a big round picture, Play / Shuffle, and their albums as large covers. */
@Composable
fun ArtistPage(name: String) {
    val artist = App.artists.firstOrNull { nameKey(it.name) == nameKey(name) }
    if (artist == null) { Column { PageHeader(name); Text("This artist isn't in your library any more.", color = Secondary, modifier = Modifier.padding(20.dp)) }; return }
    val albums = remember(artist) { artist.albums.sortedWith(compareByDescending<Album> { it.year }.thenByDescending { it.created }) }
    val songs = remember(albums) { albums.reversed().flatMap { it.songs } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp)) {
            IconButton(onClick = { Nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MaterialTheme.colorScheme.primary) }
        }
        AlbumGrid(albums, showYear = true, header = {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(artist.songs.firstOrNull(), 170.dp, 85.dp, pixels = 500)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(artist.name, fontSize = 34.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    IconButton(onClick = { App.toggleFavorite(artist) }) {
                        Icon(if (App.isFavorite(artist)) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Text((if (albums.size == 1) "1 album" else "${albums.size} albums") + " · " + songCount(artist.songs.size), color = Secondary)
                Spacer(Modifier.height(12.dp))
                PlayShuffle(songs)
            }
        })
    }
}

// ---------------- An album ----------------

@Composable
fun AlbumPage(id: String) {
    val album = App.albumsById[id]
    if (album == null) { Column { PageHeader("Album"); Text("This album isn't in your library any more.", color = Secondary, modifier = Modifier.padding(20.dp)) }; return }
    val selection = remember { Selection() }
    Column(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f)) {
        item {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.Bottom) {
                if (Nav.stack.size > 1) IconButton(onClick = { Nav.back() }, modifier = Modifier.align(Alignment.Top)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MaterialTheme.colorScheme.primary) }
                Artwork(album.songs.firstOrNull(), 220.dp, 10.dp, pixels = 600)
                Spacer(Modifier.width(24.dp))
                Column {
                    Text(album.title, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(album.artist, fontSize = 20.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { Nav.open(Route.ArtistPage(album.artist)) })
                    Text(listOfNotNull(album.songs.firstOrNull()?.genre?.ifBlank { null }, album.year.takeIf { it > 0 }?.toString()).joinToString(" · "), color = Secondary, fontSize = 13.sp)
                    Spacer(Modifier.height(16.dp))
                    PlayShuffle(album.songs) {
                        IconButton(onClick = { App.toggleFavorite(album) }) { Icon(if (App.isFavorite(album)) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = MaterialTheme.colorScheme.primary) }
                        if (album.songs.any { !it.isLocal }) IconButton(onClick = { Downloads.download(album.songs) }) { Icon(Icons.Filled.Download, "Download", tint = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
        }
        itemsIndexed(album.songs, key = { _, s -> s.id }) { i, s ->
            // The artist only shows when it isn't the album's own (a guest, a compilation).
            SongRow(s, i, album.songs, selection, onPlay = { Player.play(album.songs, i) }, trackNumber = s.track,
                hideArtist = nameKey(s.artist) == nameKey(album.artist), showAlbum = false)
        }
        item { Text(lengthText(album.songs), color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(20.dp)) }
    }
    SelectionBar(selection, album.songs)
    }
}

// ---------------- Smart playlists ----------------

@Composable
fun SmartPage(kind: String) {
    val (title, songs) = when (kind) {
        "most" -> "Most Played" to App.mostPlayed.take(100)
        "recent" -> "Recently Played" to App.recentlyPlayed.take(100)
        else -> "Never Played" to App.neverPlayed
    }
    val selection = remember { Selection() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, songCount(songs.size))
        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { PlayShuffle(songs) }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
                SongRow(s, i, songs, selection, onPlay = { Player.play(songs, i) }, detail = if (kind == "most") "${s.artist} · ${playCount(App.playCount(s))}" else null)
            }
            if (songs.isEmpty()) item { Text("Nothing here yet.", color = Secondary, modifier = Modifier.padding(20.dp)) }
        }
        SelectionBar(selection, songs)
    }
}

// ---------------- Duplicates ----------------

/** Songs in the library more than once (same title and artist, within 3 seconds; `Duplicates` in :core). */
@Composable
fun DuplicatesPage() {
    val all = App.songs
    val groups by produceState<List<List<Song>>?>(null, all) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val byId = all.associateBy { it.id }
            com.linkedplayer.shared.Duplicates.find(all.map { com.linkedplayer.shared.Duplicates.Item(it.id, it.title, it.artist, it.album, it.duration.toInt()) })
                .map { g -> g.ids.mapNotNull { byId[it] } }
        }
    }
    val songs = remember(groups) { groups.orEmpty().flatten() }
    val firsts = remember(groups) { groups.orEmpty().map { it.first().id }.toSet() }
    val selection = remember { Selection() }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Duplicates", groups?.let { "${it.size} sets · " + songCount(songs.size) } ?: "Looking…")
        Text("Songs that are here more than once: the same title and artist, within 3 seconds. Remasters count; live versions and remixes don't.",
            color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp))
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
                if (s.id in firsts && i > 0) Spacer(Modifier.height(10.dp))
                SongRow(s, i, songs, selection, onPlay = { Player.play(listOf(s), 0) },
                    detail = listOf(s.album, formatTime(s.duration), if (s.isLocal) "On this PC" else if (Downloads.isDownloaded(s)) "Downloaded" else "Server").filter { it.isNotBlank() }.joinToString(" · "))
            }
            if (groups != null && songs.isEmpty()) item { Text("No duplicates found. Every song is in your library once.", color = Secondary, modifier = Modifier.padding(20.dp)) }
        }
        SelectionBar(selection, songs)
    }
}

// ---------------- Linked ----------------

@Composable
fun LinkedPage() {
    val groups = App.state.groups
    val playlistGroups = App.state.playlists.filter { it.groups.isNotEmpty() }
    // Sections (Library, each playlist) fold away; which ones stay folded is remembered.
    var collapsed by remember { mutableStateOf(Prefs.string("linkedCollapsed").orEmpty().split('\n').filter { it.isNotEmpty() }.toSet()) }
    fun toggle(key: String) {
        collapsed = if (key in collapsed) collapsed - key else collapsed + key
        Prefs.set("linkedCollapsed", collapsed.joinToString("\n"))
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { PageHeader("Linked", "Shuffle keeps these together and in order. Click a heading to show or hide its groups.") }
        if (groups.isEmpty() && playlistGroups.isEmpty()) item {
            Text("Link songs that belong together (an intro and the next track, a suite): click them in order on Songs or in a playlist, then Link in the bar at the bottom.", color = Secondary, modifier = Modifier.padding(20.dp))
        }
        if (groups.isNotEmpty()) {
            item(key = "h-library") { SectionHeading("Everywhere", groups.size, "everywhere" !in collapsed) { toggle("everywhere") } }
            if ("everywhere" !in collapsed) items(groups, key = { it.id }) { g -> GroupCard(g, null, "Library") }
        }
        for (p in playlistGroups) {
            item(key = "h-" + p.id) { SectionHeading("In “${p.name}”", p.groups.size, p.id !in collapsed) { toggle(p.id) } }
            if (p.id !in collapsed) items(p.groups, key = { p.id + it.id }) { g -> GroupCard(g, p.id, p.name) }
        }
    }
}

@Composable
private fun SectionHeading(title: String, count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (expanded) 90f else 0f)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        Text(if (count == 1) "1 group" else "$count groups", color = Secondary, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, if (expanded) "Hide" else "Show", tint = Secondary,
            modifier = Modifier.graphicsLayer { rotationZ = turn })
    }
}

@Composable
private fun GroupCard(g: LinkGroup, playlistId: String?, where: String) {
    val songs = App.songs(g.songIds)
    var coloring by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp).fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(groupColor(g)).clickable { coloring = true })
                Spacer(Modifier.width(8.dp))
                Text("${songCount(songs.size)} · $where" + if (g.color != null) " · custom color" else "", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { coloring = true }) { Text("Color…") }
                TextButton(onClick = { App.unlink(g.id, playlistId) }) { Text("Unlink") }
            }
            songs.forEachIndexed { i, s ->
                Row(Modifier.fillMaxWidth().clickable { Player.play(songs, i, playlistId) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", color = Secondary, modifier = Modifier.width(24.dp))
                    Text(s.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.artist, color = Secondary, fontSize = 13.sp, maxLines = 1)
                    IconButton(onClick = { App.moveInGroup(g.id, i, i - 1, playlistId) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, "Earlier") }
                    IconButton(onClick = { App.moveInGroup(g.id, i, i + 1, playlistId) }, enabled = i < songs.size - 1) { Icon(Icons.Filled.KeyboardArrowDown, "Later") }
                }
            }
        }
    }
    if (coloring) GroupColorDialog(g, playlistId) { coloring = false }
}

/** A color as ARGB in a signed Int (like Android's), for group colors. */
fun argbOf(c: Color): Int {
    val a = (c.alpha * 255).toInt(); val r = (c.red * 255).toInt(); val g = (c.green * 255).toInt(); val b = (c.blue * 255).toInt()
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

// ---------------- Search ----------------

@Composable
fun SearchPage() {
    val q = Nav.search.trim().lowercase()
    val artists = remember(q, App.artists) { if (q.isEmpty()) emptyList() else App.artists.filter { it.name.lowercase().contains(q) }.take(8) }
    val albums = remember(q, App.albums) { if (q.isEmpty()) emptyList() else App.albums.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }.take(12) }
    val songs = remember(q, App.songs) { if (q.isEmpty()) emptyList() else App.songs.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) }.take(80) }
    val playlists = remember(q, App.state.playlists) { if (q.isEmpty()) emptyList() else App.state.playlists.filter { it.name.lowercase().contains(q) } }
    val selection = remember { Selection() }
    LazyColumn(Modifier.fillMaxSize()) {
        item { PageHeader(if (q.isEmpty()) "Search" else "Results for “${Nav.search.trim()}”") }
        if (q.isEmpty()) item { Text("Type in the search box (top left) to search songs, artists, albums and playlists.", color = Secondary, modifier = Modifier.padding(20.dp)) }
        if (artists.isNotEmpty()) {
            item { SectionTitle("Artists") }
            items(artists, key = { "a" + it.name }) { a ->
                Row(Modifier.fillMaxWidth().clickable { Nav.open(Route.ArtistPage(a.name)) }.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(a.songs.firstOrNull(), 40.dp, 20.dp, pixels = 120); Spacer(Modifier.width(12.dp)); Text(a.name)
                }
            }
        }
        if (albums.isNotEmpty()) {
            item { SectionTitle("Albums") }
            items(albums, key = { "l" + it.id }) { a ->
                Row(Modifier.fillMaxWidth().clickable { Nav.open(Route.AlbumPage(a.id)) }.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(a.songs.firstOrNull(), 40.dp, 5.dp, pixels = 120); Spacer(Modifier.width(12.dp))
                    Column { Text(a.title); Text(a.artist, fontSize = 12.sp, color = Secondary) }
                }
            }
        }
        if (playlists.isNotEmpty()) {
            item { SectionTitle("Playlists") }
            items(playlists, key = { "p" + it.id }) { p ->
                Row(Modifier.fillMaxWidth().clickable { Nav.open(Route.PlaylistPage(p.id)) }.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlaylistArt(p, 40.dp, 5.dp); Spacer(Modifier.width(12.dp)); Text(p.name)
                }
            }
        }
        if (songs.isNotEmpty()) {
            item { SectionTitle("Songs") }
            itemsIndexed(songs, key = { _, s -> "s" + s.id }) { i, s -> SongRow(s, i, songs, selection, onPlay = { Player.play(songs, i) }) }
        }
    }
}

@Composable
fun SectionTitle(text: String) = Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 6.dp))
