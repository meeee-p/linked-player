package com.linkedplayer.app.ui.library

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.common.sizeText
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.shared.songCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the songs about to be downloaded are, and how big each quality would be. */
private class DownloadOptions(
    val original: String,
    val sizes: Map<StreamQuality, Long>,
    /** Qualities that would make at least one song smaller. */
    val convertible: List<StreamQuality>,
    /** Per quality: songs that are already at or below it and download as they are. */
    val unchanged: Map<StreamQuality, Int>,
)

private fun describe(context: Context, songs: List<Song>): DownloadOptions {
    val tracks = songs.mapNotNull { RemoteLibrary.track(context, it.id) }
    val formats = tracks.groupingBy { it.suffix.uppercase().ifBlank { "?" } }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key }
    val lossless = tracks.isNotEmpty() && tracks.all { it.lossless }
    val detail = when {
        lossless -> {
            val depths = tracks.map { it.bitDepth }.filter { it > 0 }.distinct()
            val rates = tracks.map { it.sampleRate }.filter { it > 0 }.distinct()
            if (depths.size == 1 && rates.size == 1) {
                val k = rates[0] / 1000.0
                " · ${depths[0]}-bit/" + (if (k == k.toInt().toDouble()) "${k.toInt()}" else "%.1f".format(k)) + " kHz"
            } else ""
        }
        tracks.map { it.bitRate }.distinct().size == 1 && tracks.first().bitRate > 0 -> " · ${tracks.first().bitRate} kbps"
        else -> ""
    }
    val convertible = StreamQuality.entries.filter { q -> q != StreamQuality.Original && tracks.any { Downloads.convertible(it, q) } }
    return DownloadOptions(
        original = formats.take(3).joinToString(", ") + (if (formats.size > 3) "…" else "") + detail,
        sizes = StreamQuality.entries.associateWith { Downloads.estimateBytes(context, songs, it) },
        convertible = convertible,
        unchanged = convertible.associateWith { q -> tracks.count { !Downloads.convertible(it, q) } },
    )
}

/** Asks which quality to download in: the original files, or a smaller MP3. */
@Composable
internal fun DownloadQualityDialog(vm: AppViewModel, songs: List<Song>) {
    val ctx = LocalContext.current
    val options by produceState<DownloadOptions?>(null, songs) {
        value = withContext(Dispatchers.IO) { describe(ctx, songs) }
    }
    var choice by remember { mutableStateOf(vm.settings.downloadQuality ?: StreamQuality.Original) }
    var remember by remember { mutableStateOf(false) }
    val album = songs.map { it.album }.distinct().singleOrNull()

    AlertDialog(
        onDismissRequest = { vm.downloads.cancelRequest() },
        title = { Text(if (album != null && songs.size > 1) "Download \"$album\"" else if (songs.size == 1) "Download \"${songs[0].title}\"" else "Download ${songCount(songs.size)}") },
        text = {
            val o = options
            if (o == null) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                Column {
                    QualityOption(
                        "Original", "${o.original} · ${sizeText(o.sizes[StreamQuality.Original] ?: 0)}",
                        choice == StreamQuality.Original
                    ) { choice = StreamQuality.Original }
                    o.convertible.forEach { q ->
                        val same = o.unchanged[q] ?: 0
                        QualityOption(
                            "MP3 ${q.kbps} kbps",
                            "About ${sizeText(o.sizes[q] ?: 0)}" + if (same > 0) " · $same already smaller, kept as they are" else "",
                            choice == q
                        ) { choice = q }
                    }
                    if (o.convertible.isEmpty()) {
                        Text(
                            "These files are already compressed, so they download as they are.",
                            fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { remember = !remember }.padding(top = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = remember, onCheckedChange = { remember = it })
                        Text("Always use this quality", fontSize = 15.sp)
                    }
                    Text(
                        "You can change this later in the Server tab.",
                        fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(start = 12.dp)
                    )
                }
            }
        },
        confirmButton = {
            RedTextButton("Download", enabled = options != null) { vm.downloads.start(songs, choice, remember) }
        },
        dismissButton = { RedTextButton("Cancel") { vm.downloads.cancelRequest() } }
    )
}

@Composable
private fun QualityOption(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(start = 4.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(detail, fontSize = 13.sp, color = Secondary)
        }
    }
}
