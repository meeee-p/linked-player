package com.linkedplayer.desktop

import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.animation.core.animateFloatAsState

import androidx.compose.animation.core.animateDpAsState

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream

/** Favorite Songs' cover: a star on the accent color. */
@Composable
fun FavoritesArt(size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 10)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Star, null, tint = Color.White, modifier = Modifier.size(size / 2))
    }
}

/**
 * A playlist (or Favorite Songs, which works like one: the star on any song feeds it, it can't be
 * deleted, and links made there are library-wide). Drag the handles to reorder; select songs with
 * Ctrl+click (in the order they should play) and Link them.
 */
@Composable
fun PlaylistPage(id: String) {
    val p = App.playlist(id)
    if (p == null) { Column { PageHeader("Playlist"); Text("This playlist was deleted.", color = Secondary, modifier = Modifier.padding(20.dp)) }; return }
    SongListPage(
        title = p.name,
        description = p.description,
        art = { PlaylistArt(p, 200.dp, 10.dp) },
        songs = App.songs(p.songIds),
        missing = p.songIds.distinct().size - App.songs(p.songIds).size,
        playlistId = p.id,
        reorder = { ids -> App.setPlaylistOrder(p.id, ids) },
        addMusic = { ids -> App.addToPlaylist(p.id, ids) },
        inList = p.songIds.toSet(),
        actions = {
            var editing by remember { mutableStateOf(false) }
            var confirmDelete by remember { mutableStateOf(false) }
            IconButton(onClick = { App.toggleFavorite(p) }) { Icon(if (p.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite playlist", tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, "Edit", tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.DeleteOutline, "Delete playlist", tint = MaterialTheme.colorScheme.primary) }
            if (editing) EditPlaylistDialog(p) { editing = false }
            if (confirmDelete) AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("Delete “${p.name}”?") },
                text = { Text("The songs stay in your library. Only the playlist (and its links) is removed, on every device.") },
                confirmButton = { TextButton(onClick = { confirmDelete = false; Nav.back(); if (Nav.current is Route.PlaylistPage) Nav.root(Route.Recent); App.deletePlaylist(p.id) }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            )
        },
    )
}

@Composable
fun FavoritesPage() {
    SongListPage(
        title = "Favorite Songs",
        description = "",
        art = { FavoritesArt(200.dp) },
        songs = App.favoriteSongs,
        missing = 0,
        playlistId = FAVORITES,
        reorder = { ids -> App.setFavoritesOrder(ids) },
        addMusic = { ids -> App.setFavorite(App.songs(ids), true) },
        inList = App.favoriteIds,
        empty = "Star songs anywhere (or use Add Music) to keep them here.",
    )
}

@Composable
private fun SongListPage(
    title: String,
    description: String,
    art: @Composable () -> Unit,
    songs: List<Song>,
    missing: Int,
    playlistId: String,
    reorder: (List<String>) -> Unit,
    addMusic: (List<String>) -> Unit,
    inList: Set<String>,
    empty: String = "This playlist is empty. Use Add Music to fill it.",
    actions: @Composable RowScope.() -> Unit = {},
) {
    val selection = remember { Selection() }
    val listState = rememberLazyListState()
    var shown by remember(songs) { mutableStateOf(songs) }
    // Linked songs sitting together are one block: one item in the list, dragged as one piece by
    // the handle on its first song, passing other blocks whole.
    val groupKey = if (playlistId == FAVORITES) null else playlistId
    val groupOf = { id: String -> App.group(id, groupKey)?.id }
    val blocks = remember(shown, App.state) { LinkedBlocks.blocks(shown.map { it.id }, groupOf) }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val f = from.key as? String
        val t = to.key as? String
        if (f != null && t != null) {
            val ids = LinkedBlocks.move(shown.map { it.id }, f, t, groupOf)
            val byId = shown.associateBy { it.id }
            shown = ids.mapNotNull { byId[it] }
            reorder(ids)
        }
    }
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f), state = listState) {
        item {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.Bottom) {
                if (Nav.stack.size > 1) IconButton(onClick = { Nav.back() }, modifier = Modifier.align(Alignment.Top)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = MaterialTheme.colorScheme.primary) }
                art()
                Spacer(Modifier.width(24.dp))
                Column {
                    Text(title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    if (description.isNotBlank()) Text(description, color = Secondary)
                    Text(lengthText(songs) + if (missing > 0) " · ${songCount(missing)} can't be found" else "", color = Secondary, fontSize = 13.sp)
                    Spacer(Modifier.height(16.dp))
                    PlayShuffle(songs, playlistId = playlistId) {
                        ContextMenuArea(items = { listMenu(songs, playlistId) }) {
                            IconButton(onClick = {}) { Icon(Icons.Filled.MoreHoriz, "More (right-click)", tint = MaterialTheme.colorScheme.primary) }
                        }
                        actions()
                    }
                }
            }
        }
        if (shown.isEmpty()) item { Text(empty, color = Secondary, modifier = Modifier.padding(20.dp)) }
        items(blocks, key = { shown[it.first].id }) { block ->
            ReorderableItem(reorderState, key = shown[block.first].id) { dragging ->
                val lift by animateDpAsState(if (dragging) 10.dp else 0.dp)
                val scale by animateFloatAsState(if (dragging) 1.01f else 1f)
                Surface(shadowElevation = lift, color = MaterialTheme.colorScheme.background, modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
                    Column {
                        for (i in block) {
                            val s = shown[i]
                            SongRow(s, i, shown, selection, onPlay = { Player.play(shown, i, playlistId) }, playlistId = playlistId, trailing = {
                                // One handle per linked group, on its first song: the group moves as one.
                                if (i == block.first) Icon(Icons.Filled.DragHandle, if (block.count() > 1) "Drag to reorder the linked songs" else "Drag to reorder", tint = Secondary, modifier = Modifier.draggableHandle().padding(horizontal = 4.dp))
                                else Spacer(Modifier.width(32.dp))
                            })
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().clickable { adding = true }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AddCircle, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text("Add Music", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    SelectionBar(selection, shown, playlistId)
    }
    if (adding) AddMusicDialog(title, inList, onAdd = addMusic) { adding = false }
}

/** Add Music: search the library and tick songs (or whole albums) to add, like Apple Music's sheet. */
@Composable
fun AddMusicDialog(name: String, inList: Set<String>, onAdd: (List<String>) -> Unit, onDone: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    val q = query.trim().lowercase()
    val songs = remember(q, App.songs) {
        if (q.isEmpty()) App.recentlyAdded.take(60)
        else App.songs.filter { it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album.lowercase().contains(q) }.take(200)
    }
    Dialog(onDismissRequest = onDone) {
        Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 6.dp, modifier = Modifier.width(560.dp).height(620.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Add to “$name”", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDone) { Text("Cancel") }
                    Button(onClick = { onAdd(picked.toList()); onDone() }, enabled = picked.isNotEmpty()) { Text(if (picked.isEmpty()) "Add" else "Add ${picked.size}") }
                }
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Songs, artists, albums") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Text(if (q.isEmpty()) "Recently Added" else "Results", color = Secondary, fontSize = 12.sp)
                LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(songs, key = { _, s -> s.id }) { _, s ->
                        val already = s.id in inList
                        val on = s.id in picked
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !already) { if (on) picked.remove(s.id) else picked.add(s.id) }.padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Artwork(s, 40.dp, 5.dp, pixels = 120)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (already) "Already in the list" else "${s.artist} · ${s.album}", fontSize = 12.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(
                                if (already || on) Icons.Filled.CheckCircle else Icons.Filled.AddCircleOutline, null,
                                tint = if (already) Secondary else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Name, description and image of a playlist (the image is made small, as sync sends it). */
@Composable
fun EditPlaylistDialog(p: Playlist, onDone: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var description by remember { mutableStateOf(p.description) }
    var art by remember { mutableStateOf<String?>(null) }
    var removeArt by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Edit Playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlaylistArt(p.copy(art = if (removeArt) null else art ?: p.art), 96.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        TextButton(onClick = { pickImage()?.let { art = it; removeArt = false } }) { Text("Choose Image…") }
                        if (p.art != null || art != null) TextButton(onClick = { art = null; removeArt = true }) { Text("Use First Song's Cover") }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Description") })
            }
        },
        confirmButton = { TextButton(onClick = { App.editPlaylist(p.id, name, description, art, removeArt); onDone() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/** Picks an image file and returns it as a 600 px JPEG in base64 (as the phones send playlist images). */
private fun pickImage(): String? {
    val d = FileDialog(null as Frame?, "Choose an image", FileDialog.LOAD)
    d.setFilenameFilter { _, n -> n.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") } }
    d.isVisible = true
    val file = d.file ?: return null
    return runCatching {
        val src = ImageIO.read(File(d.directory, file)) ?: return null
        val scale = minOf(1.0, 600.0 / maxOf(src.width, src.height))
        val w = (src.width * scale).toInt().coerceAtLeast(1); val h = (src.height * scale).toInt().coerceAtLeast(1)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        out.createGraphics().apply { drawImage(src.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH), 0, 0, null); dispose() }
        val bytes = ByteArrayOutputStream().also { ImageIO.write(out, "jpg", it) }.toByteArray()
        Base64.getEncoder().encodeToString(bytes)
    }.getOrNull()
}
