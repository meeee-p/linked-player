package com.linkedplayer.app.ui.library

import android.content.Context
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.ConfirmDialog
import com.linkedplayer.app.ui.parts.FormDialog
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.GroupBar
import com.linkedplayer.app.ui.parts.GroupColorPickerDialog
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.SearchField
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.groupColor
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.shared.LinkedNames
import com.linkedplayer.shared.songCount

/** Library → Linked: every linked group, everywhere and in each playlist, with a search and Unlink All. */
@Composable
internal fun LinkedPage(page: LibraryPage) = GlassPage(bar = { BackBar(page) }, under = false) {
    val vm = page.vm
    // The search box: group names, song titles and artists (every typed word must be there).
    var query by rememberSaveable { mutableStateOf("") }
    val searching = query.isNotBlank()
    fun List<LinkGroup>.matching(): List<LinkGroup> = if (!searching) this else filter { g ->
        val songs = g.songIds.mapNotNull(vm::songById)
        LinkedNames.matches(query, g.name, songs.map { it.title }, songs.map { it.artist })
    }
    val everywhere = vm.lists.groups.matching()
    val inPlaylists = vm.lists.playlists.map { it to it.groups.matching() }.filter { it.second.isNotEmpty() }
    // Sections (Everywhere, each playlist) fold away; which ones stay folded is remembered.
    val prefs = LocalContext.current.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var folded by remember { mutableStateOf(prefs.getStringSet("linkedCollapsed", null).orEmpty().toSet()) }

    /** One section. While searching, every section with a match is open. */
    fun LazyListScope.section(key: String, title: String, playlist: Playlist?, groups: List<LinkGroup>) {
        val open = searching || key !in folded
        item(key = "header-$key") {
            SectionHeader(title, groups.size, open) {
                folded = if (key in folded) folded - key else folded + key
                prefs.edit { putStringSet("linkedCollapsed", folded) }
            }
        }
        if (open) items(groups, key = { key + it.id }) { group ->
            val place = if (playlist == null) vm.lists.groups.indexOf(group) else vm.lists.groups.size + playlist.groups.indexOf(group)
            Box(Modifier.animateItem()) { GroupCard(vm, group, vm.groupColor(place, group), playlist) }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = LocalBars.current) {
        item { LinkedHeader(vm, query) { query = it } }
        if (everywhere.isEmpty() && inPlaylists.isEmpty()) item {
            if (searching) Text(
                "No linked groups match. The search looks at group names, song titles and artists.",
                fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp)
            ) else Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Link, contentDescription = null, tint = Secondary, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text("Nothing linked yet", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Link songs that belong together, like an intro and the song after it.",
                    fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 40.dp, vertical = 6.dp)
                )
            }
        }
        if (everywhere.isNotEmpty()) section("everywhere", "Everywhere", null, everywhere)
        inPlaylists.forEach { (p, groups) -> section(p.id, "In \"${p.name}\"", p, groups) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun LinkedHeader(vm: AppViewModel, query: String, onQuery: (String) -> Unit) {
    val count = vm.lists.groupCount
    var confirming by remember { mutableStateOf(false) }
    if (confirming) ConfirmDialog(
        "Unlink all songs?",
        "Removes all $count linked groups, everywhere and in every playlist, on all your devices " +
            "(server sync passes it on). The songs themselves, playlists and favorites stay as they are.",
        "Unlink All", { confirming = false }, vm.lists::unlinkAll,
    )
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LargeTitle("Linked") }
            if (count > 0) {
                RedTextButton("Unlink All", fontSize = 15) { confirming = true }
                Spacer(Modifier.width(8.dp))
            }
        }
        Text(
            "Linked songs always play back to back, in this order, when you shuffle. " +
                "Link songs everywhere from Songs, or just inside one playlist from that playlist: " +
                "long-press a song, tap the others in order, then tap ⋯ → Link (in a playlist: ⋯ → Link in this playlist). " +
                "Linked songs also stay together when you drag them in a playlist. Tap a group's name to rename it, its color dot to change its color, and a heading to show or hide its groups.",
            fontSize = 15.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp)
        )
        if (count > 0) {
            SearchField(query, onQuery, placeholder = "Search groups and songs")
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** A section's title; tap it to show or hide its groups. */
@Composable
private fun SectionHeader(text: String, count: Int, open: Boolean, onToggle: () -> Unit) {
    val turn by animateFloatAsState(if (open) 90f else 0f, label = "chevron")
    val tick = rememberTick()
    Row(
        Modifier.fillMaxWidth()
            .clickable { tick(); onToggle() }
            .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.width(8.dp))
        Text(if (count == 1) "1 group" else "$count groups", fontSize = 14.sp, color = Secondary)
        Spacer(Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = if (open) "Hide" else "Show",
            tint = Secondary, modifier = Modifier.graphicsLayer { rotationZ = turn }
        )
    }
}

/**
 * One linked group, library-wide or a [playlist]'s own: its color dot and name (tap to change
 * them), its songs in order with move buttons, and Unlink.
 */
@Composable
internal fun GroupCard(vm: AppViewModel, group: LinkGroup, color: Color, playlist: Playlist?) {
    var recoloring by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val songs = group.songIds.map(vm::songById)
    val titles = songs.mapNotNull { it?.title }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).clickable { recoloring = true }.semantics { contentDescription = "Change color" },
                contentAlignment = Alignment.Center
            ) { Box(Modifier.size(12.dp).clip(CircleShape).background(color)) }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { renaming = true }.padding(vertical = 2.dp)) {
                Text(LinkedNames.shown(group.name, titles), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    songCount(songs.size) + " · " + (playlist?.name ?: "Library") + if (group.color != null) " · custom color" else "",
                    fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            RedTextButton("Unlink", fontSize = 13) { vm.lists.unlinkGroup(group.id, playlist?.id) }
        }
        songs.forEachIndexed { i, song ->
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                GroupBar(color, joinTop = i > 0, joinBottom = i < songs.lastIndex, inset = 8.dp)
                Spacer(Modifier.width(12.dp))
                Text("${i + 1}", Modifier.width(20.dp), color = Secondary, fontSize = 15.sp)
                Artwork(group.songIds[i], 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(song?.title ?: "Missing song", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                    if (song != null) Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Secondary)
                }
                IconButton(onClick = { vm.lists.moveInGroup(group.id, i, -1, playlist?.id) }, enabled = i > 0) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up")
                }
                IconButton(onClick = { vm.lists.moveInGroup(group.id, i, 1, playlist?.id) }, enabled = i < songs.lastIndex) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down")
                }
            }
        }
    }

    if (renaming) RenameGroupDialog(group.name, LinkedNames.auto(titles), { vm.lists.renameGroup(group.id, it, playlist?.id) }) { renaming = false }
    if (recoloring) GroupColorPickerDialog(
        current = group.color, songIds = group.songIds,
        onPick = { vm.lists.setGroupColor(group.id, it, playlist?.id); recoloring = false },
        onDismiss = { recoloring = false }
    )
}

/** Rename a linked group; an empty name (or Use Automatic Name) goes back to the [automatic] one, made from its songs. */
@Composable
private fun RenameGroupDialog(name: String?, automatic: String, onRename: (String?) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(name.orEmpty()) }
    FormDialog("Rename Linked Group", "Rename", onDismiss, { onRename(text); onDismiss() }) {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(automatic, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        Spacer(Modifier.height(8.dp))
        Text("Leave it empty to name the group after its songs.", fontSize = 13.sp, color = Secondary)
        if (name != null) {
            Spacer(Modifier.height(4.dp))
            RedTextButton("Use Automatic Name", fontSize = 14) { onRename(null); onDismiss() }
        }
    }
}
