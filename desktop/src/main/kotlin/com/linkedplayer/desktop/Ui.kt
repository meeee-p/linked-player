package com.linkedplayer.desktop

import androidx.compose.ui.graphics.luminance

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuRepresentation
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// ---------------- Navigation ----------------

/** The pages, like the phones' Library routes. The sidebar picks the first; pages open more on top. */
sealed interface Route {
    data object Recent : Route
    data object Songs : Route
    data object Albums : Route
    data object Artists : Route
    data object Linked : Route
    data object Duplicates : Route
    data object Favorites : Route
    data class Smart(val kind: String) : Route
    data class AlbumPage(val id: String) : Route
    data class ArtistPage(val name: String) : Route
    data class PlaylistPage(val id: String) : Route
    data object Search : Route
    data object Stats : Route
    data class StatsDetail(val route: String) : Route
    data object Server : Route
    data object Settings : Route
}

object Nav {
    val stack = mutableStateListOf<Route>(Route.Recent)
    val current: Route get() = stack.last()
    fun root(r: Route) { stack.clear(); stack.add(r) }
    fun open(r: Route) { if (stack.lastOrNull() != r) stack.add(r) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.size - 1) }
    var search by mutableStateOf("")
    var showUpNext by mutableStateOf(Prefs.bool("showUpNext", false))
    fun toggleUpNext() { showUpNext = !showUpNext; Prefs.set("showUpNext", showUpNext) }
    var nowPlaying by mutableStateOf(false)
    /** Songs waiting for "Add to Playlist…". */
    var addToPlaylist by mutableStateOf<List<Song>?>(null)
}

// ---------------- Theme ----------------

val Secondary: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
fun LinkedTheme(content: @Composable () -> Unit) {
    val dark = when (App.theme) { ThemeMode.System -> isSystemInDarkTheme(); ThemeMode.Light -> false; ThemeMode.Dark -> true }
    val accent = App.accent.color
    val scheme = if (dark) darkColorScheme(
        primary = accent, onPrimary = Color.White, background = Color(0xFF1C1C1E), surface = Color(0xFF1C1C1E),
        surfaceVariant = Color(0xFF2C2C2E), surfaceContainer = Color(0xFF242426), onSurfaceVariant = Color(0xFF98989F),
        outlineVariant = Color(0xFF38383A), secondaryContainer = accent.copy(alpha = 0.25f),
    ) else lightColorScheme(
        primary = accent, onPrimary = Color.White, background = Color.White, surface = Color.White,
        surfaceVariant = Color(0xFFF2F2F7), surfaceContainer = Color(0xFFF5F5F7), onSurfaceVariant = Color(0xFF6E6E73),
        outlineVariant = Color(0xFFE0E0E5), secondaryContainer = accent.copy(alpha = 0.15f),
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContextMenuRepresentation provides IconContextMenu, content = content)
    }
}

// ---------------- The window ----------------

@Composable
fun AppWindow(window: java.awt.Window? = null) {
    LinkedTheme {
        // Windows' title bar takes the app's colors (and follows theme changes).
        val scheme = MaterialTheme.colorScheme
        val dark = scheme.background.luminance() < 0.5f
        LaunchedEffect(window, scheme.background, scheme.onBackground) {
            if (window != null) repeat(20) {
                if (TitleBar.apply(window, scheme.background, scheme.onBackground, scheme.outlineVariant, dark)) return@LaunchedEffect
                kotlinx.coroutines.delay(100)
            }
        }
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxSize()) {
                    Sidebar()
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        PlayerBar()
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.weight(1f)) {
                            Box(Modifier.weight(1f).fillMaxHeight()) { Pages() }
                            // Up Next grows in from the right; the page beside it narrows with it
                            // instead of jumping to its new size.
                            val panel by animateDpAsState(if (Nav.showUpNext) 341.dp else 0.dp, tween(280))
                            if (panel > 0.dp) {
                                Box(Modifier.width(panel).fillMaxHeight().clipToBounds()) {
                                    Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(341.dp)) {
                                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        UpNextPanel(Modifier.width(340.dp).fillMaxHeight())
                                    }
                                }
                            }
                        }
                    }
                }
                AnimatedVisibility(Nav.nowPlaying, enter = fadeIn(), exit = fadeOut()) { NowPlayingView() }
                Snack(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
                Nav.addToPlaylist?.let { songs -> AddToPlaylistDialog(songs) { Nav.addToPlaylist = null } }
                CrashDialog()
                if (!Player.available) MissingPlayerNote(Modifier.align(Alignment.BottomStart).padding(16.dp))
            }
        }
    }
}

@Composable
private fun Pages() {
    AnimatedContent(
        targetState = Nav.stack.toList(),
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "pages",
    ) { stack ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            when (val r = stack.last()) {
                Route.Recent -> RecentPage()
                Route.Songs -> SongsPage()
                Route.Albums -> AlbumsPage()
                Route.Artists -> ArtistsPage()
                Route.Linked -> LinkedPage()
                Route.Duplicates -> DuplicatesPage()
                Route.Favorites -> FavoritesPage()
                is Route.Smart -> SmartPage(r.kind)
                is Route.AlbumPage -> AlbumPage(r.id)
                is Route.ArtistPage -> ArtistPage(r.name)
                is Route.PlaylistPage -> PlaylistPage(r.id)
                Route.Search -> SearchPage()
                Route.Stats -> StatsPage()
                is Route.StatsDetail -> StatsDetailPage(r.route)
                Route.Server -> ServerPage()
                Route.Settings -> SettingsPage()
            }
        }
    }
}

@Composable
private fun Snack(modifier: Modifier) {
    val text = App.snack
    LaunchedEffect(text) { if (text != null) { delay(2500); if (App.snack == text) App.snack = null } }
    AnimatedVisibility(text != null, modifier, enter = fadeIn(), exit = fadeOut()) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp) {
            Text(text.orEmpty(), color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
        }
    }
}

@Composable
private fun MissingPlayerNote(modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Text("Playback isn't available: libmpv-2.dll wasn't found next to the app. Reinstall Linked Player.", modifier = Modifier.padding(12.dp), fontSize = 13.sp)
    }
}

@Composable
private fun CrashDialog() {
    var text by remember { mutableStateOf(runCatching { File(Files.dir, "last_crash.txt").takeIf { it.exists() }?.readText() }.getOrNull()) }
    val t = text ?: return
    AlertDialog(
        onDismissRequest = { File(Files.dir, "last_crash.txt").delete(); text = null },
        title = { Text("Linked Player crashed last time") },
        text = { Box(Modifier.heightIn(max = 320.dp)) { LazyColumn { item { Text(t, fontSize = 11.sp) } } } },
        confirmButton = {
            TextButton(onClick = {
                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(t), null)
                App.showSnack("Copied")
            }) { Text("Copy details") }
        },
        dismissButton = { TextButton(onClick = { File(Files.dir, "last_crash.txt").delete(); text = null }) { Text("Close") } },
    )
}

// ---------------- Sidebar ----------------

@Composable
private fun Sidebar() {
    val bg = MaterialTheme.colorScheme.surfaceContainer
    var naming by remember { mutableStateOf(false) }
    Column(Modifier.width(232.dp).fillMaxHeight().background(bg)) {
        // Search
        Row(
            Modifier.padding(12.dp).fillMaxWidth().height(34.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Search, null, tint = Secondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f)) {
                if (Nav.search.isEmpty()) Text("Search", color = Secondary, fontSize = 14.sp)
                BasicTextField(
                    Nav.search,
                    onValueChange = { Nav.search = it; if (it.isNotBlank() && Nav.current != Route.Search) Nav.root(Route.Search) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (Nav.search.isNotEmpty()) Icon(Icons.Filled.Close, "Clear", tint = Secondary, modifier = Modifier.size(16.dp).clickable { Nav.search = ""; Nav.root(Route.Recent) })
        }
        LazyColumn(Modifier.weight(1f)) {
            item { SideHeader("Library") }
            item { SideRow("Recently Added", Icons.Filled.Schedule, Route.Recent) }
            item { SideRow("Artists", Icons.Filled.Mic, Route.Artists) }
            item { SideRow("Albums", Icons.Filled.Album, Route.Albums) }
            item { SideRow("Songs", Icons.Filled.MusicNote, Route.Songs) }
            item { SideRow("Linked", Icons.Filled.Link, Route.Linked) }
            item { SideRow("Duplicates", Icons.Filled.ContentCopy, Route.Duplicates) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SideHeader("Playlists") }
                    IconButton(onClick = { naming = true }, modifier = Modifier.size(28.dp).padding(end = 8.dp)) {
                        Icon(Icons.Filled.Add, "New playlist", tint = Secondary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            item { SideRow("Favorite Songs", Icons.Filled.Star, Route.Favorites) }
            item { SideRow("Most Played", Icons.Filled.Whatshot, Route.Smart("most")) }
            item { SideRow("Recently Played", Icons.Filled.History, Route.Smart("recent")) }
            item { SideRow("Never Played", Icons.Filled.NewReleases, Route.Smart("never")) }
            items(App.sortedPlaylists, key = { it.id }) { p -> SideRow(p.name, Icons.AutoMirrored.Filled.QueueMusic, Route.PlaylistPage(p.id), star = p.favorite) }
        }
        if (App.localScanning) {
            // How far the music folders' scan has got (a big library takes a while the first time).
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(scanText(), fontSize = 12.sp, color = Secondary)
                Spacer(Modifier.height(4.dp))
                if (App.scanDone > 0) LinearProgressIndicator(progress = { App.scanDone.toFloat() / maxOf(1, App.scanTotal) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (Offline.active) {
            // Offline: only songs on this PC are shown (as on the Android phone).
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CloudOff, null, tint = Secondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (Offline.unreachable) "Offline: server not reachable" else "Offline mode", fontSize = 12.sp, color = Secondary, modifier = Modifier.weight(1f))
                if (Offline.manual && !Offline.unreachable) Text("Turn off", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { Offline.changeManual(false) })
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SideRow("Stats", Icons.Filled.BarChart, Route.Stats)
        SideRow("Server", Icons.Filled.Dns, Route.Server)
        SideRow("Settings", Icons.Filled.Settings, Route.Settings)
        Spacer(Modifier.height(8.dp))
    }
    if (naming) NameDialog("New Playlist", "") { name -> naming = false; if (name != null) Nav.root(Route.PlaylistPage(App.createPlaylist(name))) }
}

@Composable
private fun SideHeader(text: String) =
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Secondary, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))

@Composable
private fun SideRow(label: String, icon: ImageVector, route: Route, star: Boolean = false) {
    val selected = Nav.stack.firstOrNull() == route
    Row(
        Modifier.padding(horizontal = 8.dp, vertical = 1.dp).fillMaxWidth().height(32.dp).clip(RoundedCornerShape(7.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable { Nav.root(route) }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (star) Icon(Icons.Filled.Star, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
    }
}

// ---------------- Shared page pieces ----------------

/** A page's top: a back arrow when there's somewhere to go back to, a large title, and actions. */
@Composable
fun PageHeader(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (Nav.stack.size > 1) {
            IconButton(onClick = { Nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, fontSize = 14.sp, color = Secondary)
        }
        actions()
    }
}

/** Play and Shuffle, side by side, as in Apple Music. */
@Composable
fun PlayShuffle(songs: List<Song>, playlistId: String? = null, extra: @Composable RowScope.() -> Unit = {}) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { Player.play(songs, playlistId = playlistId) }, enabled = songs.isNotEmpty(), shape = RoundedCornerShape(8.dp)) {
            Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Play")
        }
        var menu by remember { mutableStateOf(false) }
        Box {
            FilledTonalButton(onClick = { Player.shufflePlay(songs, playlistId = playlistId) }, enabled = songs.isNotEmpty(), shape = RoundedCornerShape(8.dp)) {
                Icon(Icons.Filled.Shuffle, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Shuffle")
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Filled.ArrowDropDown, "Shuffle options", modifier = Modifier.size(18.dp).clickable { menu = true })
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Shuffle") }, onClick = { menu = false; Player.shufflePlay(songs, false, playlistId) })
                DropdownMenuItem(text = { Text("Smart Shuffle (artists spread out)") }, onClick = { menu = false; Player.shufflePlay(songs, true, playlistId) })
            }
        }
        extra()
    }
}

/** Which songs are selected, in the order they were picked (that's the order they link in). */
class Selection {
    val ids = mutableStateListOf<String>()
    var anchor: Int = -1
    fun clear() { ids.clear(); anchor = -1 }
    val active: Boolean get() = ids.isNotEmpty()
}

/** The bar shown while songs are selected: how many, Link, and the rest of the song menu. */
@Composable
fun SelectionBar(selection: Selection, songs: List<Song>, playlistId: String? = null, linkInPlaylist: Boolean = playlistId != null) {
    if (!selection.active) return
    val picked = selection.ids.mapNotNull { id -> songs.firstOrNull { it.id == id } }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(songCount(picked.size) + " selected", fontWeight = FontWeight.SemiBold)
                Text(if (picked.size < 2) "Click more songs, in the order they should play, to link them." else "They'll link in the order you picked them.", fontSize = 12.sp, color = Secondary)
            }
            TextButton(onClick = { App.link(picked.map { it.id }, if (linkInPlaylist) playlistId else null); selection.clear() }, enabled = picked.size >= 2) {
                Icon(Icons.Filled.Link, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(if (linkInPlaylist) "Link in Playlist" else "Link")
            }
            TextButton(onClick = { Player.playNext(picked); selection.clear() }) { Text("Play Next") }
            TextButton(onClick = { Nav.addToPlaylist = picked; selection.clear() }) { Text("Add to Playlist…") }
            TextButton(onClick = { App.setFavorite(picked, true); selection.clear() }) { Text("Favorite") }
            if (playlistId != null && playlistId != FAVORITES) TextButton(onClick = { App.removeFromPlaylist(playlistId, picked.map { it.id }.toSet()); selection.clear() }) { Text("Remove") }
            IconButton(onClick = { selection.clear() }) { Icon(Icons.Filled.Close, "Clear selection") }
        }
    }
}

const val FAVORITES = "favorites"

/** A song's right-click menu: the same everywhere (as on the phones). */
fun songMenu(s: Song, playlistId: String? = null, onAlbumPage: Boolean = false): List<ContextMenuItem> = buildList {
    // The same order everywhere (and as on the phones).
    if (playlistId != null && playlistId != FAVORITES) add(ContextMenuItem("Remove from Playlist") { App.removeFromPlaylist(playlistId, setOf(s.id)) })
    add(ContextMenuItem(if (playlistId == null || playlistId == FAVORITES) "Add to Playlist…" else "Add to Another Playlist…") { Nav.addToPlaylist = listOf(s) })
    add(ContextMenuItem("Play Next") { Player.playNext(App.withGroup(s, playlistId)) })
    add(ContextMenuItem("Add to Queue") { Player.addToQueue(App.withGroup(s, playlistId)) })
    add(ContextMenuItem(if (App.isFavorite(s)) "Unfavorite" else "Favorite") { App.toggleFavorite(s) })
    add(ContextMenuItem("Start Radio") { appScope.launch { Radio.start(s) } })
    if (!s.isLocal || App.serverCopyOfLocal[s.id] != null) {
        val server = App.serverSong(s)
        if (server != null && Downloads.isDownloaded(server)) add(ContextMenuItem("Remove Download") { Downloads.remove(listOf(s)) })
        else if (!s.isLocal) add(ContextMenuItem("Download") { Downloads.download(listOf(s)) })
    }
    if (!onAlbumPage) add(ContextMenuItem("Go to Album") { Nav.open(Route.AlbumPage(s.albumId)) })
    add(ContextMenuItem("Go to Artist") { Nav.open(Route.ArtistPage(s.libraryArtist)) })
}

/** The menu for a whole list (album, playlist, artist). */
fun listMenu(songs: List<Song>, exceptPlaylist: String? = null): List<ContextMenuItem> = buildList {
    add(ContextMenuItem("Add to Playlist…") { Nav.addToPlaylist = songs })
    add(ContextMenuItem("Play Next") { Player.playNext(songs) })
    add(ContextMenuItem("Add to Queue") { Player.addToQueue(songs) })
    songs.randomOrNull()?.let { seed -> add(ContextMenuItem("Start Radio") { appScope.launch { Radio.start(seed) } }) }
    if (songs.any { !it.isLocal }) add(ContextMenuItem("Download") { Downloads.download(songs) })
}

/** The icon beside a right-click menu item, picked by its wording so every menu matches. */
fun menuIcon(label: String): ImageVector? = when {
    label == "Remove from Playlist" -> Icons.Filled.RemoveCircleOutline
    label.startsWith("Add to") && label.contains("Playlist") -> Icons.AutoMirrored.Filled.PlaylistAdd
    label == "Play Next" -> Icons.AutoMirrored.Filled.PlaylistPlay
    label == "Add to Queue" -> Icons.AutoMirrored.Filled.QueueMusic
    label.startsWith("Favorite") -> Icons.Filled.StarOutline
    label.startsWith("Unfavorite") -> Icons.Filled.Star
    label == "Start Radio" -> Icons.Filled.Radio
    label.startsWith("Download") -> Icons.Filled.Download
    label.startsWith("Remove Download") -> Icons.Filled.FileDownloadOff
    label == "Go to Album" -> Icons.Filled.Album
    label == "Go to Artist" -> Icons.Filled.Person
    label.startsWith("Sleep") -> Icons.Filled.Bedtime
    label.contains("A–B") || label.contains("Loop") -> Icons.Filled.Repeat
    else -> null
}

/**
 * Right-click menus drawn like the app's other menus, with an icon beside each item
 * (Compose's default context menu has text only).
 */
@OptIn(ExperimentalComposeUiApi::class)
object IconContextMenu : ContextMenuRepresentation {
    @Composable
    override fun Representation(state: ContextMenuState, items: () -> List<ContextMenuItem>) {
        val status = state.status
        if (status !is ContextMenuState.Status.Open) return
        val list = remember(status) { items() }
        androidx.compose.ui.window.Popup(
            popupPositionProvider = androidx.compose.ui.window.rememberPopupPositionProviderAtPosition(status.rect.center),
            onDismissRequest = { state.status = ContextMenuState.Status.Closed },
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp), tonalElevation = 3.dp, shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(Modifier.width(IntrinsicSize.Max).widthIn(min = 200.dp).padding(vertical = 6.dp)) {
                    list.forEach { item ->
                        val icon = menuIcon(item.label)
                        Row(
                            Modifier.fillMaxWidth().clickable { state.status = ContextMenuState.Status.Closed; item.onClick() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            else Spacer(Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(item.label, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A song in a list: linked-group bar, cover or track number, title and artist, album, length,
 * favorite star and where it's from. Click selects (Ctrl adds, Shift picks a range), double-click
 * plays, right-click opens the song menu.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun SongRow(
    s: Song,
    index: Int,
    list: List<Song>,
    selection: Selection?,
    onPlay: () -> Unit,
    playlistId: String? = null,
    trackNumber: Int? = null,
    hideArtist: Boolean = false,
    showAlbum: Boolean = true,
    detail: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val playing = Player.current?.id == s.id
    val group = App.group(s.id, if (playlistId == FAVORITES) null else playlistId)
    val selected = selection?.ids?.contains(s.id) == true
    val order = selection?.ids?.indexOf(s.id) ?: -1
    // The keys held at the moment of the click (read from the press itself, which is reliable).
    var mods by remember { mutableStateOf<PointerKeyboardModifiers?>(null) }
    ContextMenuArea(items = { songMenu(s, playlistId, onAlbumPage = trackNumber != null) }) {
        Row(
            Modifier.fillMaxWidth().height(if (trackNumber != null && hideArtist) 44.dp else 54.dp)
                .alpha(if (Offline.canPlay(s)) 1f else 0.38f)
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .onPointerEvent(PointerEventType.Press) { mods = it.keyboardModifiers }
                .combinedClickable(
                    onClick = {
                        if (selection == null) { onPlay(); return@combinedClickable }
                        // Like the phones' selection mode: each click adds a song (in the order
                        // they should play, which is the order they link in) or takes it out.
                        // Shift+click adds everything between. Double-click plays.
                        val m = mods
                        when {
                            m != null && m.isShiftPressed && selection.anchor >= 0 -> {
                                val range = if (selection.anchor <= index) selection.anchor..index else index..selection.anchor
                                for (i in range) list.getOrNull(i)?.id?.let { if (it !in selection.ids) selection.ids.add(it) }
                            }
                            selected -> selection.ids.remove(s.id)
                            else -> { selection.ids.add(s.id); selection.anchor = index }
                        }
                    },
                    onDoubleClick = { selection?.clear(); onPlay() },
                )
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The linked group's bar: one unbroken line down the group.
            Box(Modifier.width(4.dp).fillMaxHeight().background(group?.let { groupColor(it) } ?: Color.Transparent))
            Spacer(Modifier.width(12.dp))
            if (trackNumber != null) {
                Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                    if (playing) Icon(Icons.Filled.GraphicEq, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                    else Text(if (trackNumber > 0) "$trackNumber" else "", color = Secondary, fontSize = 13.sp)
                }
            } else {
                Box {
                    Artwork(s, 40.dp, 5.dp, pixels = 120)
                    if (playing) Box(Modifier.size(40.dp).clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.GraphicEq, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    if (order >= 0) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                            Text("${order + 1}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (playing) MaterialTheme.colorScheme.primary else Color.Unspecified, modifier = Modifier.weight(1f, fill = false))
                    if (App.isFavorite(s)) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Star, "Favorite", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp)) }
                    val dl = Downloads.states[s.id]
                    if (dl != null) { Spacer(Modifier.width(4.dp)); Icon(if (dl == Downloads.State.Done) Icons.Filled.DownloadDone else Icons.Filled.Downloading, null, tint = Secondary, modifier = Modifier.size(13.dp)) }
                    else if (!s.isLocal && App.localSongs.isNotEmpty()) { Spacer(Modifier.width(4.dp)); Icon(Icons.Outlined.Cloud, "Streaming", tint = Secondary, modifier = Modifier.size(13.dp)) }
                }
                val sub = detail ?: if (hideArtist) null else s.artist
                if (!sub.isNullOrBlank()) Text(sub, fontSize = 12.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (showAlbum) Text(s.album, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.7f).padding(horizontal = 8.dp))
            Text(formatTime(s.duration), fontSize = 13.sp, color = Secondary, modifier = Modifier.width(48.dp))
            trailing()
        }
    }
}

/** A linked group's bar color: its own, the album art's, or the accent. */
@Composable
fun groupColor(g: LinkGroup): Color {
    g.color?.let { return Color(it) }
    GroupArtColors.colorFor(g)?.let { return Color(it) }
    return MaterialTheme.colorScheme.primary
}

/** "A", "B"… above each run of a list. */
@Composable
fun LetterHeader(text: String) {
    Text(
        text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Secondary,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(start = 20.dp, top = 10.dp, bottom = 4.dp)
    )
}

/** Splits a sorted list into runs by [label], each item keeping its place in the whole list. */
fun <T> letterSections(items: List<T>, label: (T) -> String): List<Pair<String, List<IndexedValue<T>>>> {
    val out = ArrayList<Pair<String, MutableList<IndexedValue<T>>>>()
    items.forEachIndexed { i, it ->
        val l = label(it)
        if (out.isEmpty() || out.last().first != l) out += l to mutableListOf()
        out.last().second += IndexedValue(i, it)
    }
    return out
}

/** Asks for a name (new playlist, rename). null = cancelled. */
@Composable
fun NameDialog(title: String, initial: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onDone(name) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

/** "Add to Playlist…": pick a playlist, or make a new one with these songs. */
@Composable
fun AddToPlaylistDialog(songs: List<Song>, onDone: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDone) {
        Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 6.dp, modifier = Modifier.width(380.dp).heightIn(max = 520.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(if (songs.size == 1) "Add to Playlist" else "Add ${songs.size} Songs", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    item {
                        Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp)); Text("New Playlist…")
                        }
                    }
                    items(App.sortedPlaylists, key = { it.id }) { p ->
                        Row(Modifier.fillMaxWidth().clickable { App.addToPlaylist(p.id, songs.map { it.id }); onDone() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            PlaylistArt(p, 40.dp, 6.dp); Spacer(Modifier.width(10.dp))
                            Column { Text(p.name); Text(songCount(p.songIds.size), fontSize = 12.sp, color = Secondary) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = onDone) { Text("Cancel") } }
            }
        }
    }
    if (naming) NameDialog("New Playlist", "") { name -> naming = false; if (name != null) { App.createPlaylist(name, songs.map { it.id }); onDone() } }
}
