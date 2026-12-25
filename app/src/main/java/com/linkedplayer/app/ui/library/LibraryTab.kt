package com.linkedplayer.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.TagEdit
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.AddToPlaylistDialog
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.ArtworkDialog
import com.linkedplayer.app.ui.parts.Chevron
import com.linkedplayer.app.ui.parts.GlassBar
import com.linkedplayer.app.ui.parts.GroupTag
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.NewPlaylistDialog
import com.linkedplayer.app.ui.parts.PageStack
import com.linkedplayer.app.ui.parts.Pages
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.clearGlass
import com.linkedplayer.app.ui.parts.rememberPageStack

/**
 * What every page of the Library tab works with: the library ([vm]), the player, the linked songs'
 * colors, and where it can go. [backLabel] is the title of the page before it.
 */
@Stable
internal class LibraryPage(
    val vm: AppViewModel,
    val controller: MediaController?,
    val tags: Map<Long, GroupTag>,
    val backLabel: String,
    private val stack: PageStack,
    /** Opens a dialog over the page. */
    val show: (LibraryDialog) -> Unit,
    /** Writes tags into the songs' files, once Android has asked for permission. */
    val saveTags: (List<Pair<Song, TagEdit>>) -> Unit,
) {
    fun open(route: String) = stack.open(route)
    fun back() = stack.back()
}

/** The dialogs any library page can open. */
internal sealed interface LibraryDialog {
    class EditSong(val song: Song) : LibraryDialog
    class EditAlbum(val album: Album) : LibraryDialog
    class Artwork(val album: Album) : LibraryDialog
    /** The playlist picker for [songs]; [except] is a playlist to leave out (the one you're in). */
    class AddToPlaylist(val songs: List<Song>, val except: String?) : LibraryDialog
}

/**
 * The library's pages by route. A route is a page's name, with what it's about after a slash
 * ("album/123"), which [title] and [show] are given.
 */
private class Destination(val title: (AppViewModel, String) -> String, val show: @Composable (LibraryPage, String) -> Unit) {
    constructor(title: String, show: @Composable (LibraryPage) -> Unit) : this({ _, _ -> title }, { page, _ -> show(page) })
}

private val destinations: Map<String, Destination> = mapOf(
    "songs" to Destination("Songs") { SongsPage(it) },
    "artists" to Destination("Artists") { ArtistsPage(it) },
    "albums" to Destination("Albums") { AlbumsPage(it) },
    "playlists" to Destination("Playlists") { PlaylistsPage(it) },
    "favorites" to Destination("Favorite Songs") { FavoritesPage(it) },
    "search" to Destination("Search") { SearchPage(it) },
    "linked" to Destination("Linked") { LinkedPage(it) },
    "missing" to Destination("Missing Info") { MissingInfoPage(it) },
    "duplicates" to Destination("Duplicates") { DuplicatesPage(it) },
    "suggest" to Destination({ _, _ -> "Suggest Info" }) { page, scope -> SuggestPage(page, scope) },
    "downloaded" to Destination("Downloaded") { DownloadedPage(it) },
    "downloaded/artists" to Destination("Downloaded Artists") { DownloadedArtistsPage(it) },
    "downloaded/albums" to Destination("Downloaded Albums") { DownloadedAlbumsPage(it) },
    "downloaded/songs" to Destination("Downloaded Songs") { DownloadedSongsPage(it) },
    "smart" to Destination({ _, kind -> SmartList.of(kind).title }) { page, kind -> SmartPage(page, SmartList.of(kind)) },
    "artist" to Destination({ _, name -> name }) { page, name ->
        // Gone means renamed by an edit, or deleted: back to the page before.
        page.vm.findArtist(name)?.let { ArtistPage(page, it) } ?: LaunchedEffect(name) { page.back() }
    },
    "album" to Destination({ vm, id -> vm.albumById(id)?.title ?: "Album" }) { page, id ->
        page.vm.albumById(id)?.let { AlbumPage(page, it) } ?: LaunchedEffect(id) { page.back() }
    },
    "playlist" to Destination({ vm, id -> vm.lists.playlistById(id)?.name ?: "Playlist" }) { page, id ->
        page.vm.lists.playlistById(id)?.let { PlaylistPage(page, it) } ?: LaunchedEffect(id) { page.back() }
    },
)

private fun destination(route: String): Destination? = destinations[route] ?: destinations[route.substringBefore('/')]

/** What [route] is called, in its page's title and on the Back button of the page after it. */
internal fun titleOf(vm: AppViewModel, route: String?): String =
    route?.let { destination(it)?.title?.invoke(vm, it.substringAfter('/')) } ?: "Library"

@Composable
internal fun LibraryTab(vm: AppViewModel, controller: MediaController?, tags: Map<Long, GroupTag>, reselect: Int) {
    val stack = rememberPageStack(reselect)
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }
    val saveTags = rememberTagSaver(vm)

    // Pages asked for from elsewhere, like tapping the album or artist in Now Playing.
    LaunchedEffect(vm.libraryRequest) {
        val route = vm.libraryRequest ?: return@LaunchedEffect
        if (stack.routes.lastOrNull() != route) stack.open(route)
        vm.libraryRequestHandled()
    }

    Box(Modifier.fillMaxSize()) {
        Pages(stack) { routes ->
            val backLabel = titleOf(vm, routes.getOrNull(routes.size - 2))
            val page = remember(vm, controller, tags, backLabel, saveTags) { LibraryPage(vm, controller, tags, backLabel, stack, { dialog = it }, saveTags) }
            val route = routes.lastOrNull()
            if (route == null) LibraryHome(page) else destination(route)?.show?.invoke(page, route.substringAfter('/'))
        }
        // Saving tags: a bar over the page, just under the phone's status bar.
        if (vm.savingTags) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = LocalBars.current.calculateTopPadding()))
    }

    val close = { dialog = null }
    when (val d = dialog) {
        is LibraryDialog.EditSong -> EditSongDialog(d.song, close) { edit -> close(); saveTags(listOf(d.song to edit)) }
        is LibraryDialog.EditAlbum -> EditAlbumDialog(d.album, close) { edit -> close(); saveTags(d.album.songs.map { it to edit }) }
        is LibraryDialog.Artwork -> ArtworkDialog(d.album, close) { art ->
            close()
            val edit = TagEdit(artwork = art.jpeg, artworkWidth = art.width, artworkHeight = art.height)
            saveTags(d.album.songs.map { it to edit })
        }
        is LibraryDialog.AddToPlaylist -> AddToPlaylistDialog(
            playlists = vm.lists.sortedPlaylists.filter { it.id != d.except },
            onPick = { id -> close(); vm.lists.addToPlaylist(id, d.songs.map { it.id }) },
            onCreate = { name -> close(); vm.lists.createPlaylist(name, d.songs.map { it.id }) },
            onDismiss = close,
        )
        null -> {}
    }
}

/** Top bar of a library page: a round back button on the left, optional actions on the right. */
@Composable
internal fun BackBar(page: LibraryPage, title: String? = null, showTitle: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null) =
    GlassBar(page::back, page.backLabel, title, showTitle, actions)

// ---------------- Library home ----------------

@Composable
private fun LibraryHome(page: LibraryPage) {
    val vm = page.vm
    var creating by remember { mutableStateOf(false) }
    if (creating) NewPlaylistDialog(page) { creating = false }
    val bars = LocalBars.current
    val recent = remember(vm.albums) { vm.albums.sortedByDescending { a -> a.songs.maxOfOrNull { it.dateAdded } ?: 0L }.take(12) }
    LazyColumn(
        Modifier.fillMaxSize().padding(top = bars.calculateTopPadding()),
        contentPadding = PaddingValues(bottom = bars.calculateBottomPadding())
    ) {
        item {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LargeTitle("Library") }
                IconButton(onClick = { creating = true }, modifier = Modifier.padding(top = 8.dp, end = 16.dp).size(44.dp).clearGlass(CircleShape)) {
                    Icon(Icons.Filled.Add, contentDescription = "New playlist", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(26.dp))
                }
            }
        }
        if (Offline.active) item { OfflineNote() }
        // Search has its own button beside the tabs.
        item {
            LibraryCard(
                page, listOfNotNull(
                    CardRow("playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
                    CardRow("artists", "Artists", Icons.Filled.Mic),
                    CardRow("albums", "Albums", Icons.Filled.Album),
                    CardRow("songs", "Songs", Icons.Filled.MusicNote),
                    CardRow("downloaded", "Downloaded", Icons.Outlined.ArrowCircleDown).takeIf { vm.hasStreaming },
                    CardRow("linked", "Linked", Icons.Filled.Link),
                    CardRow("missing", "Missing Info", Icons.Filled.ErrorOutline),
                    CardRow("duplicates", "Duplicates", Icons.Filled.ContentCopy),
                )
            )
        }
        if (recent.isNotEmpty()) item {
            Text("Recently added", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 28.dp, bottom = 10.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(recent, key = { it.id }) { album ->
                    Column(Modifier.width(150.dp).bouncyClickable { page.open("album/${album.id}") }) {
                        Artwork(album.coverSong, 150.dp, corner = 14.dp)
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

@Composable
private fun OfflineNote() {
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

/** A card of rows that each open a page. */
internal class CardRow(val route: String, val label: String, val icon: ImageVector)

@Composable
internal fun LibraryCard(page: LibraryPage, rows: List<CardRow>) = LibraryCard(rows, page::open)

@Composable
internal fun LibraryCard(rows: List<CardRow>, open: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        rows.forEachIndexed { i, row ->
            Row(Modifier.fillMaxWidth().clickable { open(row.route) }.height(52.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(row.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.label, fontSize = 20.sp, modifier = Modifier.weight(1f))
                        Chevron()
                    }
                    if (i < rows.lastIndex) HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}
