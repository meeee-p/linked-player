package com.linkedplayer.app.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.MusicBrainz
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.Suggested
import com.linkedplayer.app.library.UNKNOWN_ALBUM
import com.linkedplayer.app.state.Suggestions
import com.linkedplayer.app.ui.parts.AccentFill
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.PillButton
import com.linkedplayer.app.ui.parts.PreparedArt
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.pastHeader
import com.linkedplayer.shared.songCount
import kotlinx.coroutines.launch

/**
 * Suggested values for missing tags, from the rest of the album, the file name and folders, and
 * (on request) MusicBrainz. Everything starts ticked; untick what's wrong, then save.
 * [scope] is "all" or "album:<id>".
 */
@Composable
internal fun SuggestPage(page: LibraryPage, scope: String) {
    val vm = page.vm
    val ctx = LocalContext.current
    val coroutines = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val found = remember(scope) { Suggestions(ctx, scope.substringAfter("album:", "").toLongOrNull()) }
    LaunchedEffect(found, vm.songs) { found.read(vm.songs, vm.albums) }

    // The Save button stays above the bars, so this page doesn't scroll behind them.
    GlassPage(bar = { BackBar(page, "Suggest Info", listState.pastHeader()) }, under = false) {
        Column(Modifier.fillMaxSize().padding(LocalBars.current)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                item {
                    Column {
                        LargeTitle("Suggest Info")
                        Text(
                            "Fills in missing tags from the rest of the album and from file and folder names. " +
                                "Untick anything that looks wrong, then save. Your files only change when you save.",
                            fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        MusicBrainzCard(found) { coroutines.launch { found.lookUp() } }
                        Spacer(Modifier.height(8.dp))
                        Summary(found)
                    }
                }
                for ((album, songs) in found.byAlbum) {
                    val id = songs.first().albumId
                    item(key = "a$id") { AlbumRow(album, songs.first().id) }
                    found.covers[id]?.let { cover -> item(key = "art$id") { CoverRow(cover, found.ticked(found.coverKey(id))) { found.toggle(found.coverKey(id)) } } }
                    items(songs.filter { it.id in found.found }, key = { "s${it.id}" }) { SongSuggestions(it, found) }
                }
            }
            val chosen = found.chosen
            Button(
                onClick = { page.saveTags(found.edits()); page.back() },
                enabled = chosen > 0 && !vm.savingTags,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(50.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
            ) {
                Icon(Icons.Filled.AutoFixHigh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (chosen == 1) "Save 1 change" else "Save $chosen changes", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun MusicBrainzCard(found: Suggestions, onLookUp: () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant
) {
    Column(Modifier.padding(14.dp)) {
        Text("MusicBrainz", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Look albums up in the free MusicBrainz database for years, genres, track numbers, " +
                "album artists and missing covers. About a second per album.",
            fontSize = 13.sp, color = Secondary
        )
        Spacer(Modifier.height(8.dp))
        val now = found.lookingUp
        if (now != null) {
            val (done, all) = now
            LinearProgressIndicator(progress = { done.toFloat() / all }, modifier = Modifier.fillMaxWidth())
            Text("Looking up ${done + 1} of $all…", fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp))
        } else PillButton(
            if (found.result == null) "Look up on MusicBrainz" else "Look up again",
            Icons.Filled.TravelExplore, Modifier.fillMaxWidth(), enabled = found.canLookUp, onClick = onLookUp
        )
        found.result?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp)) }
    }
}

/** How many songs there's something for. */
@Composable
private fun Summary(found: Suggestions) {
    val missing = found.needy.size
    val helped = found.found.size
    val nothing = when {
        !found.ready -> return Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        found.covers.isNotEmpty() || helped > 0 -> null
        missing == 0 -> "Every song here has its tags filled in."
        else -> "No suggestions yet for ${songCount(missing)} with missing info." + if (found.result == null) " Try looking them up on MusicBrainz." else ""
    }
    if (nothing != null) Text(nothing, color = Secondary, modifier = Modifier.padding(20.dp))
    else Text(
        (if (helped == 1) "1 song has suggestions" else "$helped songs have suggestions") + if (missing > helped) " · ${missing - helped} still without" else "",
        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
    )
}

@Composable
private fun AlbumRow(album: Album?, cover: Long) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically
) {
    Artwork(cover, 40.dp)
    Spacer(Modifier.width(10.dp))
    Column(Modifier.weight(1f)) {
        Text(album?.title ?: UNKNOWN_ALBUM, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(album?.artist.orEmpty(), fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CoverRow(cover: PreparedArt, ticked: Boolean, onToggle: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically
) {
    Checkbox(ticked, { onToggle() })
    cover.preview?.let { Image(it, "Suggested cover", Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) }
    Spacer(Modifier.width(10.dp))
    Column {
        Text("Cover art", fontSize = 15.sp)
        Text("from the Cover Art Archive (MusicBrainz)", fontSize = 12.sp, color = Secondary)
    }
}

@Composable
private fun SongSuggestions(song: Song, found: Suggestions) = Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
    Text(
        song.title, Modifier.padding(start = 12.dp, top = 6.dp),
        fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
    found.found[song.id].orEmpty().forEach { (field, suggested) ->
        val key = found.keyOf(song, field)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { found.toggle(key) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(found.ticked(key), { found.toggle(key) })
            Column(Modifier.weight(1f)) {
                Text("${field.label}: ${suggested.value}", fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(suggested.source.label, fontSize = 12.sp, color = Secondary)
            }
        }
    }
}
