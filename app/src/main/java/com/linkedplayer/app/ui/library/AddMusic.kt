package com.linkedplayer.app.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.LibrarySearch
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.ArtistPicture
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.FullDialog
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.OpenRow
import com.linkedplayer.app.ui.parts.PageBackHandler
import com.linkedplayer.app.ui.parts.PageStack
import com.linkedplayer.app.ui.parts.Pages
import com.linkedplayer.app.ui.parts.PlaylistArtwork
import com.linkedplayer.app.ui.parts.SearchField
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SectionTitle
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.rememberPageStack
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.shared.songCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The "+ Add Music" row at the bottom of a playlist, like Apple Music. */
@Composable
internal fun AddMusicRow(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(64.dp).clickable(onClick = onClick).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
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

private enum class PickState { None, Picked, Added }

/** The songs picked in Add Music so far. Songs [already] in the playlist can't be picked. */
@Stable
private class MusicPicker(private val already: Set<Long>, val picked: SnapshotStateList<Long>) {
    private val pickedSet by derivedStateOf { picked.toSet() }

    /** One song's state, or a whole album's: picked once all of it is. */
    fun stateOf(songs: List<Song>): PickState {
        val free = songs.filter { it.id !in already }
        return when {
            free.isEmpty() -> PickState.Added
            free.all { it.id in pickedSet } -> PickState.Picked
            else -> PickState.None
        }
    }

    fun toggle(songs: List<Song>) {
        val free = songs.map { it.id }.filter { it !in already }
        if (free.all { it in pickedSet }) picked.removeAll(free.toSet()) else picked.addAll(free.filter { it !in pickedSet })
    }
}

/**
 * Picks songs to add to the playlist [name], laid out like Apple Music's "Add to" sheet: a search
 * bar, then the library's pages to browse. The songs already [inList] show as added. Nothing
 * changes until the ✓ button, which gives the picked songs to [onAdd].
 */
@Composable
internal fun AddMusicDialog(vm: AppViewModel, name: String, inList: List<Long>, onAdd: (List<Long>) -> Unit, onDismiss: () -> Unit) {
    // The picks stay when the list changes underneath (a sync brings in a song).
    val picked = remember { mutableStateListOf<Long>() }
    val picker = remember(inList) { MusicPicker(inList.toSet(), picked) }
    var query by remember { mutableStateOf("") }

    FullDialog(onDismiss) {
        val stack = rememberPageStack()
        PageBackHandler(enabled = query.isNotEmpty()) { query = "" }
        // ✕   Add to "Name"   ✓
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.Filled.Close, "Cancel", onClick = onDismiss)
            Text(
                "Add to “$name”", fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
            )
            RoundButton(Icons.Filled.Check, "Add ${songCount(picked.size)}", filled = true, enabled = picked.isNotEmpty()) { onAdd(picked.toList()); onDismiss() }
        }
        SearchField(query, { query = it }, placeholder = "Artists, albums, songs")
        Spacer(Modifier.height(4.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (query.isNotBlank()) Results(vm, query, picker) { route -> query = ""; stack.open(route) }
            else Pages(stack) { routes -> PickerPage(vm, picker, routes.lastOrNull(), titleOf(vm, routes.getOrNull(routes.size - 2)), stack) }
        }
        AnimatedVisibility(picked.isNotEmpty()) {
            Text(
                "${songCount(picked.size)} selected · tap ✓ to add them to the end",
                fontSize = 13.sp, color = Secondary, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }
    }
}

/** A round header button: gray, or [filled] with the accent color. */
@Composable
private fun RoundButton(icon: ImageVector, label: String, filled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val alpha by animateFloatAsState(if (enabled) 1f else 0.35f, label = "roundButton")
    Box(
        Modifier.size(44.dp).alpha(alpha).clip(CircleShape)
            .background(if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .bouncyClickable { if (enabled) onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, tint = if (filled) Color.White else LocalContentColor.current, modifier = Modifier.size(if (filled) 26.dp else 24.dp))
    }
}

/** One of the library's pages, by the Library tab's own routes. */
@Composable
private fun PickerPage(vm: AppViewModel, picker: MusicPicker, route: String?, backLabel: String, stack: PageStack) {
    val about = route.orEmpty().substringAfter('/')
    val artist = if (route?.startsWith("artist/") == true) vm.findArtist(about) else null
    // Worked out once per page, not on every frame.
    val songs: List<Song>? = remember(route, vm.songs, vm.lists.favorites, vm.downloads.states) {
        when (route?.substringBefore('/')) {
            "songs" -> Sorting.sortSongs(vm.songs, SongSort.Title)
            "favorites" -> vm.songsFor(vm.lists.favorites)
            "downloaded" -> vm.songs.filter(vm.downloads::isDone)
            "smart" -> SmartList.of(about).songs(vm)
            "album" -> vm.albumById(about)?.songs
            "playlist" -> vm.lists.playlistById(about)?.let { vm.songsFor(it.songIds) }
            "artist" -> artist?.songs
            else -> null
        }
    }
    val open = stack::open

    LazyColumn(Modifier.fillMaxSize()) {
        if (route != null) item(key = "back") {
            Row(
                Modifier.clickable(onClick = stack::back).padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(backLabel, color = MaterialTheme.colorScheme.primary, fontSize = 17.sp)
            }
        }
        item(key = "title") { LargeTitle(titleOf(vm, route)) }
        when (route) {
            null -> item {
                LibraryCard(
                    listOfNotNull(
                        CardRow("artists", "Artists", Icons.Filled.Mic),
                        CardRow("albums", "Albums", Icons.Filled.Album),
                        CardRow("songs", "Songs", Icons.Filled.MusicNote),
                        CardRow("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
                        CardRow("favorites", "Favorite Songs", Icons.Filled.Star),
                        CardRow("downloaded", "Downloaded", Icons.Filled.DownloadForOffline).takeIf { Downloads.State.Done in vm.downloads.states.values },
                        CardRow("smart/added", "Recently Added", Icons.Filled.Schedule),
                    ), open
                )
            }
            "artists" -> artistRows(vm.artists, open)
            "albums" -> albumRows(vm.albums, { it.artist }, open)
            "playlists" -> items(vm.lists.sortedPlaylists, key = { it.id }) { p ->
                PlainRow(p.name, songCount(p.songIds.size), { open("playlist/${p.id}") }) { PlaylistArtwork(p, 48.dp) }
            }
        }
        if (artist != null) {
            item(key = "albumsHeader") { SectionTitle("Albums", top = 16.dp) }
            albumRows(artist.albums, { a -> a.year.takeIf { it > 0 }?.toString() }, open)
            item(key = "songsHeader") { SectionTitle("Songs", top = 16.dp) }
        }
        if (songs != null) {
            if (songs.isEmpty()) item { Text("Nothing here yet.", color = Secondary, modifier = Modifier.padding(20.dp)) }
            // A whole album or playlist in one tap; the big Songs list doesn't get one.
            else if (route != "songs") item(key = "addAll") { AddAllRow(picker, songs) }
            songRows(picker, songs)
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** What a search finds. It runs in the background, a moment after you stop typing, so typing stays smooth. */
@Composable
private fun Results(vm: AppViewModel, query: String, picker: MusicPicker, open: (String) -> Unit) {
    val index by produceState<LibrarySearch.Index?>(null, vm.songs) { value = withContext(Dispatchers.Default) { LibrarySearch.Index(vm.songs) } }
    val results by produceState<LibrarySearch.Results?>(null, query, index) {
        val from = index ?: return@produceState
        delay(150)
        value = withContext(Dispatchers.Default) { LibrarySearch.search(query, from, vm.artists, vm.albums) }
    }
    val found = results ?: return Box(Modifier.fillMaxSize().padding(top = 32.dp), contentAlignment = Alignment.TopCenter) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (found.isEmpty) item { Text("No results.", color = Secondary, modifier = Modifier.padding(20.dp)) }
        if (found.songs.isNotEmpty()) item(key = "songsHeader") { SectionTitle("Songs", top = 16.dp) }
        songRows(picker, found.songs)
        if (found.albums.isNotEmpty()) item(key = "albumsHeader") { SectionTitle("Albums", top = 16.dp) }
        albumRows(found.albums, { it.artist }, open)
        if (found.artists.isNotEmpty()) item(key = "artistsHeader") { SectionTitle("Artists", top = 16.dp) }
        artistRows(found.artists, open)
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun PlainRow(title: String, subtitle: String?, onClick: () -> Unit, cover: @Composable () -> Unit) =
    OpenRow(title, subtitle, onClick, gap = 12.dp, divider = false, cover = cover)

private fun LazyListScope.artistRows(artists: List<Artist>, open: (String) -> Unit) = items(artists, key = { "r" + Sorting.nameKey(it.name) }) { a ->
    PlainRow(a.name, null, { open("artist/${a.name}") }) { ArtistPicture(a, 48.dp) }
}

private fun LazyListScope.albumRows(albums: List<Album>, subtitle: (Album) -> String?, open: (String) -> Unit) = items(albums, key = { "a" + it.id }) { a ->
    PlainRow(a.title, subtitle(a), { open("album/${a.id}") }) { Artwork(a.coverSong, 48.dp) }
}

private fun LazyListScope.songRows(picker: MusicPicker, songs: List<Song>) = items(songs, key = { "s" + it.id }) { song ->
    val state = picker.stateOf(listOf(song))
    PickRow(picker, listOf(song), state, 64.dp) {
        Artwork(song.id, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (state == PickState.Added) Secondary else Color.Unspecified)
            Text(
                if (state == PickState.Added) "Already in playlist" else "${song.artist} · ${song.album}",
                fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** "Add all N songs" at the top of an album, playlist or artist. */
@Composable
private fun AddAllRow(picker: MusicPicker, songs: List<Song>) {
    val state = picker.stateOf(songs)
    PickRow(picker, songs, state, 52.dp) {
        Text(
            when (state) {
                PickState.Added -> "All songs are in the playlist"
                PickState.Picked -> "Unselect all"
                PickState.None -> if (songs.size == 1) "Add the song" else "Add all ${songs.size} songs"
            },
            color = if (state == PickState.Added) Secondary else MaterialTheme.colorScheme.primary, fontSize = 16.sp, modifier = Modifier.weight(1f)
        )
    }
}

/** A row that picks [songs], with their state at the right. */
@Composable
private fun PickRow(picker: MusicPicker, songs: List<Song>, state: PickState, height: Dp, content: @Composable RowScope.() -> Unit) {
    val tick = rememberTick()
    Row(
        Modifier.fillMaxWidth().height(height)
            .clickable(enabled = state != PickState.Added) { tick(); picker.toggle(songs) }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        content()
        Icon(
            if (state == PickState.None) Icons.Filled.AddCircleOutline else Icons.Filled.CheckCircle,
            contentDescription = when (state) { PickState.None -> "Add"; PickState.Picked -> "Selected"; PickState.Added -> "Already added" },
            tint = if (state == PickState.Added) Secondary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp)
        )
    }
}
