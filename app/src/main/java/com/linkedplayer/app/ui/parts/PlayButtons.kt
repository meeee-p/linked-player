package com.linkedplayer.app.ui.parts

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.playList
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.library.LibraryPage

/** Play and Shuffle side by side, at the top of a list. */
@Composable
internal fun PlayShuffleRow(page: LibraryPage, songs: List<Song>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PillButton("Play", Icons.Filled.PlayArrow, Modifier.weight(1f), enabled = songs.isNotEmpty(), solid = true) { page.controller?.playList(songs) }
        ShuffleButton(page, songs, null, Modifier.weight(1f)) { open ->
            PillButton("Shuffle", Icons.Filled.Shuffle, Modifier.fillMaxWidth(), enabled = songs.isNotEmpty(), onClick = open)
        }
    }
}

/**
 * An album's or playlist's buttons, as in Apple Music: a small round Shuffle, then Play in white
 * with the cover's deep color (the other way round in the light theme). [download] adds the round
 * download button for songs from the server.
 */
@Composable
internal fun CoverPlayRow(page: LibraryPage, songs: List<Song>, playlist: Playlist? = null, download: Boolean = false) {
    val cover = LocalCover.current
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.padding(16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShuffleButton(page, songs, playlist) { open ->
            RoundGlassButton({ if (songs.isNotEmpty()) open() }) {
                Icon(
                    Icons.Filled.Shuffle, contentDescription = "Shuffle", modifier = Modifier.size(22.dp),
                    tint = scheme.onBackground.copy(alpha = if (songs.isNotEmpty()) 1f else 0.4f),
                )
            }
        }
        PillButton(
            "Play", Icons.Filled.PlayArrow, Modifier.widthIn(min = 160.dp), enabled = songs.isNotEmpty(), solid = true,
            fill = cover?.let { opaque(it.button) } ?: scheme.onBackground, onFill = cover?.let { opaque(it.onButton) } ?: scheme.background,
        ) {
            page.controller?.playList(songs, playlist = playlist)
            QueueShuffle.fromPlaylist(playlist?.id)
        }
        val remote = remember(songs, download) { if (download) songs.filter { RemoteLibrary.isRemote(it.id) } else emptyList() }
        if (remote.isNotEmpty()) DownloadButton(page.vm, remote)
    }
}

@Composable
private fun RoundGlassButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    val tick = rememberTick()
    Box(
        Modifier.size(48.dp).clearGlass(CircleShape).bouncyClickable { tick(); onClick() },
        contentAlignment = Alignment.Center
    ) { content() }
}

/**
 * Round button beside Play and Shuffle for streamed albums: downloads what isn't saved yet,
 * shows progress while downloading, and offers to remove the download once it's all saved.
 */
@Composable
private fun DownloadButton(vm: AppViewModel, songs: List<Song>) {
    val states = vm.downloads.states
    val done = songs.count { states[it.id] == Downloads.State.Done }
    val pending = songs.count { states[it.id] == Downloads.State.Pending }
    val allDone = done == songs.size
    var confirmRemove by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    RoundGlassButton({
        when {
            allDone -> confirmRemove = true
            pending > 0 && done + pending == songs.size -> vm.showSnack("Downloading $done of ${songs.size}…")
            else -> vm.downloads.ask(songs)
        }
    }) {
        when {
            allDone -> Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = scheme.onBackground, modifier = Modifier.size(22.dp))
            pending > 0 -> {
                CircularProgressIndicator(
                    progress = { done.toFloat() / songs.size },
                    modifier = Modifier.size(30.dp), strokeWidth = 2.5.dp,
                    color = scheme.primary, trackColor = scheme.primary.copy(alpha = 0.2f),
                )
                Icon(Icons.Filled.Stop, contentDescription = "Downloading", tint = scheme.primary, modifier = Modifier.size(12.dp))
            }
            else -> Icon(Icons.Filled.Download, contentDescription = "Download", tint = scheme.onBackground, modifier = Modifier.size(22.dp))
        }
    }
    if (confirmRemove) ConfirmDialog(
        "Remove download?",
        "${if (songs.size == 1) "This song" else "These ${songs.size} songs"} will be deleted from your phone. They'll still stream from your server.",
        "Remove", { confirmRemove = false },
    ) { vm.downloads.remove(songs) }
}

/** A [button] that asks how to shuffle: plain Shuffle or Smart shuffle. The last one used is checked. */
@Composable
private fun ShuffleButton(
    page: LibraryPage, songs: List<Song>, playlist: Playlist?, modifier: Modifier = Modifier, button: @Composable (open: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }

    @Composable
    fun choice(smart: Boolean, title: String, detail: String, icon: ImageVector) = DropdownMenuItem(
        text = {
            Column(Modifier.widthIn(max = 230.dp).padding(vertical = 4.dp)) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Text(detail, fontSize = 13.sp, color = Secondary)
            }
        },
        leadingIcon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingIcon = {
            if (page.vm.settings.smartShuffle == smart) Icon(Icons.Filled.Check, contentDescription = "Last used", tint = MaterialTheme.colorScheme.primary)
        },
        onClick = {
            open = false
            page.controller?.playList(page.vm.linkedShuffle(songs, smart, playlist), playlist = playlist)
            QueueShuffle.markShuffled(songs)
            QueueShuffle.fromPlaylist(playlist?.id)
        }
    )
    Box(modifier) {
        button { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choice(false, "Shuffle", "Random order. Linked songs stay together.", Icons.Filled.Shuffle)
            choice(
                true, "Smart shuffle",
                "Spreads artists out, so the same artist doesn't play twice in a row, and favors songs you haven't heard in a while.",
                Icons.Filled.AutoAwesome
            )
        }
    }
}
