package com.linkedplayer.app.ui.library

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.ArtLoader
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.InfoField
import com.linkedplayer.app.library.MissingInfo
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.SongSource
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.library.TagEdit
import com.linkedplayer.app.library.UNKNOWN_ALBUM
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.ArtCache
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.EmptyNote
import com.linkedplayer.app.ui.parts.FormDialog
import com.linkedplayer.app.ui.parts.GlassPage
import com.linkedplayer.app.ui.parts.LargeTitle
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.MissingColor
import com.linkedplayer.app.ui.parts.PillButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.SongRow
import com.linkedplayer.app.ui.parts.SongRows
import com.linkedplayer.app.ui.parts.pastTitle
import com.linkedplayer.app.ui.parts.scrolled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Editing tags (a song, an album) and the Missing Info page.

// ---------------- Metadata editor ----------------

@Composable
private fun TagField(label: String, value: String, onChange: (String) -> Unit, error: String? = null, number: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = if (error != null) {
            { Text(error) }
        } else null,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
    )
}

private fun yearError(year: String): String? =
    if (year.isBlank() || (year.length == 4 && year.all { it.isDigit() })) null else "Use 4 digits, like 1997"

/** Returns the new value if it changed, else null (leave the tag alone). */
private fun changed(old: String, new: String): String? = if (new.trim() != old.trim()) new.trim() else null

@Composable
internal fun EditSongDialog(song: Song, onDismiss: () -> Unit, onSave: (TagEdit) -> Unit) {
    val oldArtist = if (song.artist == UNKNOWN_ARTIST) "" else song.artist
    val oldAlbum = if (song.album == UNKNOWN_ALBUM) "" else song.album
    val oldYear = if (song.year > 0) song.year.toString() else ""
    val oldTrack = if (song.trackNumber > 0) song.trackNumber.toString() else ""

    var title by remember { mutableStateOf(song.title) }
    var artist by remember { mutableStateOf(oldArtist) }
    var album by remember { mutableStateOf(oldAlbum) }
    var albumArtist by remember { mutableStateOf(song.albumArtist) }
    var year by remember { mutableStateOf(oldYear) }
    var track by remember { mutableStateOf(oldTrack) }
    var genre by remember { mutableStateOf(song.genre) }

    val titleError = if (title.isBlank()) "Enter a title" else null
    val trackError = if (track.isBlank() || (track.length <= 3 && track.all { it.isDigit() })) null else "Use a number"
    val valid = titleError == null && yearError(year) == null && trackError == null

    FormDialog("Edit info", "Save", onDismiss, {
        val edit = TagEdit(
            title = changed(song.title, title),
            artist = changed(oldArtist, artist),
            album = changed(oldAlbum, album),
            albumArtist = changed(song.albumArtist, albumArtist),
            year = changed(oldYear, year),
            track = changed(oldTrack, track),
            genre = changed(song.genre, genre),
        )
        if (edit == TagEdit()) onDismiss() else onSave(edit)
    }, enabled = valid) {
        TagField("Title", title, { title = it }, titleError)
        TagField("Artist", artist, { artist = it })
        TagField("Album", album, { album = it })
        TagField("Album artist", albumArtist, { albumArtist = it })
        TagField("Genre", genre, { genre = it })
        Row {
            Box(Modifier.weight(1f)) { TagField("Year", year, { year = it }, yearError(year), number = true) }
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f)) { TagField("Track", track, { track = it }, trackError, number = true) }
        }
        Text(
            "Changes are saved into the music file, so other apps see them too.",
            fontSize = 13.sp, color = Secondary
        )
    }
}

@Composable
internal fun EditAlbumDialog(album: Album, onDismiss: () -> Unit, onSave: (TagEdit) -> Unit) {
    val oldTitle = if (album.title == UNKNOWN_ALBUM) "" else album.title
    val oldAlbumArtist = album.songs.firstOrNull()?.albumArtist ?: ""
    val oldYear = if (album.year > 0) album.year.toString() else ""

    var title by remember { mutableStateOf(oldTitle) }
    var albumArtist by remember { mutableStateOf(oldAlbumArtist) }
    var year by remember { mutableStateOf(oldYear) }

    FormDialog("Edit album", "Save", onDismiss, {
        val edit = TagEdit(
            album = changed(oldTitle, title),
            albumArtist = changed(oldAlbumArtist, albumArtist),
            year = changed(oldYear, year),
        )
        if (edit == TagEdit()) onDismiss() else onSave(edit)
    }, enabled = yearError(year) == null) {
        TagField("Album", title, { title = it })
        TagField("Album artist", albumArtist, { albumArtist = it })
        TagField("Year", year, { year = it }, yearError(year), number = true)
        Text(
            (if (album.songs.size == 1) "Saved into the song on this album." else "Saved into all ${album.songs.size} songs on this album."),
            fontSize = 13.sp, color = Secondary
        )
    }
}

/**
 * Returns a function that saves tag edits after getting Android's permission to change the files:
 * on Android 11+ the system "Allow Linked Player to modify…" prompt, on older versions the storage permission.
 */
@Composable
internal fun rememberTagSaver(vm: AppViewModel): (List<Pair<Song, TagEdit>>) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<List<Pair<Song, TagEdit>>?>(null) }

    val writeRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val edits = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && edits != null) vm.saveTags(edits)
    }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val edits = pending
        pending = null
        if (granted && edits != null) vm.saveTags(edits)
        else if (!granted) Toast.makeText(ctx, "Linked Player needs storage access to edit files", Toast.LENGTH_LONG).show()
    }

    return { edits ->
        if (Build.VERSION.SDK_INT >= 30) {
            pending = edits
            val request = MediaStore.createWriteRequest(ctx.contentResolver, edits.map { it.first.uri })
            writeRequest.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else if (
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            vm.saveTags(edits)
        } else {
            pending = edits
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
}

/** Cloud for albums that only stream, a download mark for server albums fully downloaded; null for albums on the phone. */
@Composable
internal fun albumSource(album: Album): SongSource? {
    if (album.songs.none { RemoteLibrary.isRemote(it.id) }) return null
    val states = Downloads.states
    return if (album.songs.all { !RemoteLibrary.isRemote(it.id) || states[it.id] == Downloads.State.Done }) SongSource.Downloaded
    else SongSource.Streaming
}

// ---------------- Missing info ----------------

/** Songs missing tags or artwork, with a filter per field. Tapping a song on the phone opens its editor. */
@Composable
internal fun MissingInfoPage(page: LibraryPage) {
    val vm = page.vm
    val ctx = LocalContext.current
    var field by rememberSaveable { mutableStateOf<InfoField?>(null) }
    val listState = rememberLazyListState()

    // Artwork needs loading, so it's checked once per album in the background.
    var noArt by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var artChecked by remember { mutableIntStateOf(0) }
    val albums = vm.albums
    LaunchedEffect(albums, ArtCache.version) {
        noArt = emptySet(); artChecked = 0
        for (album in albums) {
            val first = album.songs.firstOrNull() ?: continue
            val has = withContext(Dispatchers.IO) { runCatching { ArtLoader.load(ctx, first.id, 96) != null }.getOrDefault(true) }
            if (!has) noArt = noArt + album.id
            artChecked++
        }
    }
    val albumOf = remember(albums) { albums.flatMap { a -> a.songs.map { it.id to a.id } }.toMap() }

    val gaps = remember(vm.songs, noArt) {
        Sorting.sortSongs(vm.songs, SongSort.Artist).mapNotNull { s ->
            val f = MissingInfo.fields(s) + (if (albumOf[s.id] in noArt) listOf(InfoField.Artwork) else emptyList())
            if (f.isEmpty()) null else s to f
        }
    }
    val counts = remember(gaps) { InfoField.entries.associateWith { f -> gaps.count { f in it.second } } }
    val shown = remember(gaps, field) { if (field == null) gaps else gaps.filter { field in it.second } }
    val rows = remember(page, shown) { SongRows(page, shown.map { it.first }) }

    GlassPage(scrolled = listState.scrolled(), bar = { BackBar(page, "Missing Info", listState.pastTitle()) }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = LocalBars.current) {
            item {
                Column {
                    LargeTitle("Missing Info")
                    Text(
                        "Songs missing details in their tags. Tap a song on this phone to fill them in. " +
                            "Songs from your server are fixed on the server, then synced from the Server tab.",
                        fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    PillButton(
                        "Suggest fixes", Icons.Filled.AutoFixHigh,
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        enabled = gaps.isNotEmpty()
                    ) { page.open("suggest/all") }
                    if (artChecked < albums.size) {
                        Text(
                            "Checking artwork… $artChecked of ${albums.size} albums",
                            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item { FieldChip("All", gaps.size, field == null) { field = null } }
                        items(InfoField.entries.filter { (counts[it] ?: 0) > 0 }) { f ->
                            FieldChip(f.label, counts[f] ?: 0, field == f) { field = if (field == f) null else f }
                        }
                    }
                }
            }
            if (shown.isEmpty()) item { EmptyNote(if (vm.songs.isEmpty()) "No songs yet." else "Every song has its info. Nice and tidy.") }
            itemsIndexed(shown, key = { _, p -> p.first.id }) { index, (song, missing) ->
                SongRow(
                    rows, index, Modifier.animateItem(), joined = false, subtitle = "Missing " + missing.joinToString(", ") { it.label.lowercase() },
                    onClick = { if (RemoteLibrary.isRemote(song.id)) rows.play(index) else page.show(LibraryDialog.EditSong(song)) },
                )
            }
        }
    }
}

@Composable
private fun FieldChip(label: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MissingColor else MaterialTheme.colorScheme.surfaceVariant
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 14.sp, color = if (selected) Color.Black else MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(6.dp))
        Text(count.toString(), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (selected) Color.Black else Secondary)
    }
}
