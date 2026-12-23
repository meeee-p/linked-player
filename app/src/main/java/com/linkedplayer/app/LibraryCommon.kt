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


// Pieces the library pages share: song and list menus, Play/Shuffle/Download buttons, the search field, sort & filter, selection bar and playlist pickers.
// (Split out of LibraryUi.kt; the pages are opened through LibraryNav routes.)

// ---------------- Shared bits ----------------

/** The "⋯" button on a song row. */
@Composable
internal fun SongMenu(actions: List<Pair<String, () -> Unit>>, tint: Color? = null) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreHoriz, contentDescription = "More options", tint = tint ?: LocalBarTint.current ?: Secondary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { (label, action) ->
                val icon = menuIcon(label)
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { if (icon != null) Icon(icon, contentDescription = null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { open = false; action() },
                )
            }
        }
    }
}

/** The icon beside a ⋯ menu item, picked by its wording so every menu matches. */
internal fun menuIcon(label: String): ImageVector? = when {
    label == "Remove from playlist" -> Icons.Filled.RemoveCircleOutline
    label.startsWith("Add to") && label.contains("playlist") -> Icons.AutoMirrored.Filled.PlaylistAdd
    label == "Play next" -> Icons.AutoMirrored.Filled.PlaylistPlay
    label == "Play from here" -> Icons.Filled.PlayArrow
    label == "Add to queue" -> Icons.AutoMirrored.Filled.QueueMusic
    label == "Add just this song to queue" -> Icons.Filled.MusicNote
    label == "Favorite" -> Icons.Filled.StarOutline
    label.startsWith("Remove from Favorite") -> Icons.Filled.Star
    label == "Start radio" -> Icons.Filled.Radio
    label.startsWith("Download") -> Icons.Filled.Download
    label.startsWith("Remove download") -> Icons.Filled.FileDownloadOff
    label == "Go to album" -> Icons.Filled.Album
    label == "Go to artist" -> Icons.Filled.Person
    label.startsWith("Link") -> Icons.Filled.Link
    label.startsWith("Unlink") -> Icons.Filled.LinkOff
    label.startsWith("Edit") -> Icons.Filled.Edit
    label.contains("watch") -> Icons.Filled.Watch
    label.startsWith("Delete") || label.startsWith("Remove") -> Icons.Filled.DeleteOutline
    label.startsWith("Save") -> Icons.AutoMirrored.Filled.PlaylistAdd
    else -> null
}

/**
 * Everything in a song's ⋯ menu, the same on every page: queue it, add it to a playlist, favorite
 * it, go to its album or artist (unless you're already there), edit or download it, then any
 * page-specific [extra]s. Queuing a linked song brings its whole group, in order.
 */
internal fun songActions(
    vm: AppViewModel,
    controller: MediaController?,
    nav: LibraryNav,
    song: Song,
    extra: List<Pair<String, () -> Unit>> = emptyList(),
    playlist: Playlist? = null,
    onAlbumPage: Boolean = false,
    playFromHere: (() -> Unit)? = null,
): List<Pair<String, () -> Unit>> {
    val next = "Play next" to {
        val songs = vm.withGroup(song, playlist)
        controller?.playNext(songs)
        vm.showSnack(if (songs.size > 1) "Playing next (with ${songs.size - 1} linked)" else "Playing next")
    }
    val queue = "Add to queue" to {
        val songs = vm.withGroup(song, playlist)
        controller?.addToQueue(songs)
        vm.showSnack(if (songs.size > 1) "Added to queue (with ${songs.size - 1} linked)" else "Added to queue")
    }
    // Tapping a linked song plays its group from the top; this starts right at this song.
    val fromHere = if (playFromHere != null && vm.withGroup(song, playlist).let { it.size > 1 && it.first().id != song.id })
        listOf("Play from here" to playFromHere) else emptyList()
    // A linked song can also be queued on its own.
    val justThis = if (vm.withGroup(song, playlist).size > 1) listOf("Add just this song to queue" to {
        controller?.addToQueue(listOf(song))
        vm.showSnack("Added to queue")
    }) else emptyList()
    val radio = "Start radio" to { vm.startRadio(controller, song) }
    val addTo = (if (playlist != null) "Add to another playlist…" else "Add to playlist…") to { nav.addToPlaylist(listOf(song), playlist?.id) }
    val favorite = favoriteAction(vm, song)
    val goTo = goToActions(vm, nav, song, onAlbumPage)
    val edit = if (RemoteLibrary.isRemote(song.id)) emptyList() else listOf("Edit info" to { nav.editSong(song) })
    val download = downloadActions(vm, listOf(song))
    // The same order on every page; a page's own actions (Remove from playlist) come first.
    return extra + fromHere + listOf(addTo, next, queue) + justThis + listOf(favorite, radio) + download + goTo + edit
}

/** "Go to album" / "Go to artist", when those pages exist (and you're not on the album already). */
private fun goToActions(vm: AppViewModel, nav: LibraryNav, song: Song, onAlbumPage: Boolean): List<Pair<String, () -> Unit>> =
    buildList {
        if (!onAlbumPage) vm.albumIdFor(song.id)?.let { id -> add("Go to album" to { nav.open("album/$id") }) }
        (findArtist(vm, song.artist) ?: findArtist(vm, song.albumArtist))?.let { a ->
            add("Go to artist" to { nav.open("artist/${a.name}") })
        }
    }

/** Download / Remove download, for server songs. */
private fun downloadActions(vm: AppViewModel, songs: List<Song>): List<Pair<String, () -> Unit>> {
    val remote = songs.filter { RemoteLibrary.isRemote(it.id) }
    if (remote.isEmpty()) return emptyList()
    val done = remote.filter { vm.isDownloaded(it) }
    val out = ArrayList<Pair<String, () -> Unit>>()
    if (done.size < remote.size) out.add((if (remote.size == 1) "Download" else "Download all") to { vm.download(remote) })
    if (done.isNotEmpty()) out.add((if (done.size == 1) "Remove download" else "Remove downloads") to { vm.removeDownloads(done) })
    return out
}

/** Play next / Add to queue for a whole album or playlist. */
internal fun listQueueActions(
    vm: AppViewModel,
    controller: MediaController?,
    songs: List<Song>,
    nav: LibraryNav,
    except: String? = null,
): List<Pair<String, () -> Unit>> =
    listOf(
        (if (except != null) "Add to another playlist…" else "Add to playlist…") to { nav.addToPlaylist(songs, except) },
        "Play next" to { controller?.playNext(songs); vm.showSnack("Playing next") },
        "Add to queue" to { controller?.addToQueue(songs); vm.showSnack("Added to queue") },
    ) + (if (songs.isEmpty()) emptyList() else listOf("Start radio" to { vm.startRadio(controller, songs.random()) })) +
        downloadActions(vm, songs)

/** "Favorite" / "Remove from Favorite Songs" for a song's ⋯ menu. */
private fun favoriteAction(vm: AppViewModel, song: Song): Pair<String, () -> Unit> =
    (if (song.id in vm.favoriteIds) "Remove from Favorite Songs" else "Favorite") to { vm.toggleFavorite(song) }


@Composable
internal fun PlayShuffleRow(
    vm: AppViewModel, controller: MediaController?, songs: List<Song>, modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth()) {
        PillButton("Play", Icons.Filled.PlayArrow, Modifier.weight(1f), enabled = songs.isNotEmpty(), solid = true) {
            controller?.playList(songs)
            QueueShuffle.fromPlaylist(null)
        }
        Spacer(Modifier.width(12.dp))
        ShuffleButton(vm, controller, songs, Modifier.weight(1f))
    }
}

/**
 * An album's or playlist's buttons, as in Apple Music: a small round Shuffle, then Play in white
 * with the cover's deep color (the other way round in the light theme). [download] adds the round
 * download button for songs from the server.
 */
@Composable
internal fun CoverPlayRow(
    vm: AppViewModel, controller: MediaController?, songs: List<Song>, modifier: Modifier = Modifier,
    playlist: Playlist? = null, download: Boolean = false,
) {
    val cover = LocalCover.current
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        ShuffleButton(vm, controller, songs, playlist = playlist, round = true)
        PillButton(
            "Play", Icons.Filled.PlayArrow, Modifier.widthIn(min = 160.dp), enabled = songs.isNotEmpty(), solid = true,
            fill = cover?.let { opaque(it.button) } ?: scheme.onBackground, onFill = cover?.let { opaque(it.onButton) } ?: scheme.background,
        ) {
            controller?.playList(songs)
            QueueShuffle.fromPlaylist(playlist?.id)
        }
        if (download) {
            val remote = remember(songs) { songs.filter { RemoteLibrary.isRemote(it.id) } }
            if (remote.isNotEmpty()) DownloadButton(vm, remote)
        }
    }
}

/**
 * Round button beside Play and Shuffle for streamed albums: downloads what isn't saved yet,
 * shows progress while downloading, and offers to remove the download once it's all saved.
 */
@Composable
private fun DownloadButton(vm: AppViewModel, songs: List<Song>) {
    val states = vm.downloadStates
    val done = songs.count { states[it.id] == Downloads.State.Done }
    val pending = songs.count { states[it.id] == Downloads.State.Pending }
    val allDone = done == songs.size
    var confirmRemove by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    Box(
        Modifier.size(48.dp).clearGlass(CircleShape)
            .bouncyClickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                when {
                    allDone -> confirmRemove = true
                    pending > 0 && done + pending == songs.size -> vm.showSnack("Downloading $done of ${songs.size}…")
                    else -> vm.download(songs)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            allDone -> Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
            pending > 0 -> {
                CircularProgressIndicator(
                    progress = { done.toFloat() / songs.size },
                    modifier = Modifier.size(30.dp), strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                )
                Icon(Icons.Filled.Stop, contentDescription = "Downloading", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
            }
            else -> Icon(Icons.Filled.Download, contentDescription = "Download", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove download?") },
            text = { Text("${if (songs.size == 1) "This song" else "These ${songs.size} songs"} will be deleted from your phone. They'll still stream from your server.") },
            confirmButton = { RedTextButton("Remove") { confirmRemove = false; vm.removeDownloads(songs) } },
            dismissButton = { RedTextButton("Cancel") { confirmRemove = false } }
        )
    }
}

/** Shuffle button that asks: plain Shuffle or Smart shuffle. The last one used is checked. */
@Composable
private fun ShuffleButton(
    vm: AppViewModel, controller: MediaController?, songs: List<Song>, modifier: Modifier = Modifier,
    playlist: Playlist? = null, round: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    Box(modifier) {
        if (round) Box(
            Modifier.size(48.dp).clearGlass(CircleShape).bouncyClickable {
                if (songs.isNotEmpty()) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    open = true
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Shuffle, contentDescription = "Shuffle", modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onBackground.copy(alpha = if (songs.isNotEmpty()) 1f else 0.4f),
            )
        } else PillButton("Shuffle", Icons.Filled.Shuffle, Modifier.fillMaxWidth(), enabled = songs.isNotEmpty()) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ShuffleChoice(
                title = "Shuffle",
                detail = "Random order. Linked songs stay together.",
                icon = Icons.Filled.Shuffle,
                checked = !vm.smartShuffle,
            ) {
                open = false
                controller?.playList(vm.linkedShuffle(songs, smart = false, playlist = playlist))
                QueueShuffle.markShuffled(songs)
                QueueShuffle.fromPlaylist(playlist?.id)
            }
            ShuffleChoice(
                title = "Smart shuffle",
                detail = "Spreads artists out, so the same artist doesn't play twice in a row, and favors songs you haven't heard in a while.",
                icon = Icons.Filled.AutoAwesome,
                checked = vm.smartShuffle,
            ) {
                open = false
                controller?.playList(vm.linkedShuffle(songs, smart = true, playlist = playlist))
                QueueShuffle.markShuffled(songs)
                QueueShuffle.fromPlaylist(playlist?.id)
            }
        }
    }
}

@Composable
private fun ShuffleChoice(title: String, detail: String, icon: ImageVector, checked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column(Modifier.widthIn(max = 230.dp).padding(vertical = 4.dp)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(detail, fontSize = 13.sp, color = Secondary)
            }
        },
        leadingIcon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingIcon = {
            if (checked) Icon(Icons.Filled.Check, contentDescription = "Last used", tint = MaterialTheme.colorScheme.primary)
        },
        onClick = onClick
    )
}

// ---------------- Songs ----------------

@Composable
internal fun SearchField(
    query: String,
    onChange: (String) -> Unit,
    placeholder: String = "Search your songs",
    modifier: Modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    focusRequester: FocusRequester? = null,
) {
    Row(
        modifier.height(38.dp)
            .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = Secondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(placeholder, color = Secondary, fontSize = 16.sp)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().let { m -> focusRequester?.let { m.focusRequester(it) } ?: m }
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Filled.Cancel, contentDescription = "Clear search", tint = Secondary,
                modifier = Modifier.size(18.dp).clickable { onChange("") }
            )
        }
    }
}

// ---------------- Sort & filter ----------------

@Composable
private fun MenuHeader(text: String) {
    Text(text, fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
}

/**
 * The sort & filter button at the top right of a library list: sort order, All or Favorites,
 * and (for songs and albums) one artist. A dot shows when a filter is on.
 */
@Composable
internal fun <T> SortFilterButton(
    sorts: List<T>,
    sortLabel: (T) -> String,
    currentSort: T?,
    onSort: (T) -> Unit,
    favoritesOnly: Boolean,
    onFavoritesOnly: (Boolean) -> Unit,
    artistName: String? = null,
    onPickArtist: (() -> Unit)? = null,
    onClearArtist: () -> Unit = {},
    source: SourceFilter? = null,
    onSource: (SourceFilter) -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    val check: @Composable (Boolean) -> Unit = { on ->
        if (on) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
    }
    Box {
        IconButton(onClick = { open = true }) {
            Box {
                Icon(Icons.Filled.FilterList, contentDescription = "Sort and filter", tint = LocalBarTint.current ?: MaterialTheme.colorScheme.primary)
                if (favoritesOnly || artistName != null || (source != null && source != SourceFilter.All)) {
                    Box(
                        Modifier.size(8.dp).align(Alignment.TopEnd).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (sorts.isNotEmpty()) {
                MenuHeader("Sort by")
                sorts.forEach { sort ->
                    DropdownMenuItem(
                        text = { Text(sortLabel(sort)) },
                        onClick = { open = false; onSort(sort) },
                        trailingIcon = { check(sort == currentSort) }
                    )
                }
                HorizontalDivider()
            }
            MenuHeader("Show")
            DropdownMenuItem(
                text = { Text("All") },
                onClick = { open = false; onFavoritesOnly(false) },
                trailingIcon = { check(!favoritesOnly) }
            )
            DropdownMenuItem(
                text = { Text("Favorites") },
                leadingIcon = { Icon(Icons.Filled.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                onClick = { open = false; onFavoritesOnly(true) },
                trailingIcon = { check(favoritesOnly) }
            )
            if (source != null) {
                HorizontalDivider()
                MenuHeader("Where")
                SourceFilter.entries.forEach { f ->
                    DropdownMenuItem(
                        text = { Text(f.label) },
                        leadingIcon = {
                            Icon(
                                when (f) {
                                    SourceFilter.All -> Icons.Filled.LibraryMusic
                                    SourceFilter.Saved -> Icons.Filled.PhoneAndroid
                                    SourceFilter.Streaming -> Icons.Outlined.Cloud
                                },
                                contentDescription = null
                            )
                        },
                        onClick = { open = false; onSource(f) },
                        trailingIcon = { check(f == source) }
                    )
                }
            }
            if (onPickArtist != null) {
                HorizontalDivider()
                MenuHeader("Artist")
                DropdownMenuItem(
                    text = { Text(artistName ?: "All artists") },
                    onClick = { open = false; onPickArtist() },
                    trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }
                )
                if (artistName != null) {
                    DropdownMenuItem(text = { Text("Show all artists") }, onClick = { open = false; onClearArtist() })
                }
            }
        }
    }
}

/** Shows the filters that are on, each with an ✕ to clear it. */
@Composable
internal fun ActiveFilters(
    favoritesOnly: Boolean, onClearFavorites: () -> Unit, artistName: String?, onClearArtist: () -> Unit,
    source: SourceFilter = SourceFilter.All, onClearSource: () -> Unit = {},
) {
    if (!favoritesOnly && artistName == null && source == SourceFilter.All) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (favoritesOnly) FilterPill("Favorites", Icons.Filled.Star, onClearFavorites)
        if (artistName != null) FilterPill(artistName, Icons.Filled.Mic, onClearArtist)
        if (source != SourceFilter.All) {
            FilterPill(
                if (source == SourceFilter.Saved) "On phone" else "Streaming",
                if (source == SourceFilter.Saved) Icons.Filled.PhoneAndroid else Icons.Outlined.Cloud, onClearSource
            )
        }
    }
}

@Composable
private fun FilterPill(label: String, icon: ImageVector, onClear: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
            .clickable(onClick = onClear)
            .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Filled.Close, contentDescription = "Clear $label filter", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
    }
}

/** Choose one artist to filter by. */
@Composable
internal fun ArtistPickerDialog(artists: List<Artist>, onPick: (Artist?) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val shown = remember(artists, query) {
        val q = LibrarySearch.norm(query.trim())
        if (q.isEmpty()) artists else artists.filter { LibrarySearch.norm(it.name).contains(q) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filter by artist") },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search artists") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(Modifier.fillMaxWidth().height(360.dp).padding(top = 8.dp)) {
                    item {
                        Text(
                            "All artists", fontSize = 17.sp, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp)
                        )
                    }
                    items(shown, key = { Sorting.nameKey(it.name) }) { artist ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(artist) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Artwork(artist.albums.firstOrNull()?.songs?.firstOrNull()?.id, 36.dp, corner = 18.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(artist.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}

internal fun matchesArtist(song: Song, key: String?) =
    key == null || Sorting.nameKey(song.libraryArtist) == key || Sorting.nameKey(song.artist) == key

/**
 * Letting go of a dragged song must never play one: taps on list rows are ignored while a drag is
 * on and for half a second after it ends ([blocks]).
 */
object DragGuard {
    @Volatile private var until = 0L
    fun started() { until = Long.MAX_VALUE }
    fun ended() { until = android.os.SystemClock.uptimeMillis() + 500 }
    fun blocks(): Boolean = android.os.SystemClock.uptimeMillis() < until
}

/**
 * A row's drag handle with a finger-sized target (44 dp wide, the row's full height), so a touch
 * that just misses the icon drags instead of playing the song. [visible] false: the same target
 * without the icon, for the other songs of a linked group (dragging there moves the group).
 */
@Composable
fun sh.calvin.reorderable.ReorderableCollectionItemScope.DragHandle(
    description: String, tint: Color, visible: Boolean = true, onDragStarted: () -> Unit = {},
) {
    Box(
        Modifier.width(44.dp).fillMaxHeight().draggableHandle(
            onDragStarted = { DragGuard.started(); onDragStarted() },
            onDragStopped = { DragGuard.ended() },
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (visible) Icon(Icons.Filled.DragHandle, contentDescription = description, tint = tint)
    }
}
