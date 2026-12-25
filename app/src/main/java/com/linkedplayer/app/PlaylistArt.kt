package com.linkedplayer.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.shared.songCount
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Custom playlist images: one JPEG per playlist in the app's own files (they survive cache clears). */
object PlaylistArt {
    private fun dir(context: Context) = File(context.filesDir, "playlist-art")

    fun file(context: Context, id: String) = File(dir(context), "$id.jpg")

    fun save(context: Context, id: String, jpeg: ByteArray): Boolean = runCatching {
        dir(context).mkdirs()
        val tmp = File(dir(context), "$id.tmp")
        tmp.writeBytes(jpeg)
        val target = file(context, id)
        target.delete()
        tmp.renameTo(target)
    }.getOrDefault(false)

    fun delete(context: Context, id: String) {
        file(context, id).delete()
    }

    /** Deletes images whose playlist no longer exists. */
    fun removeUnused(context: Context, keepIds: Set<String>) {
        dir(context).listFiles()?.forEach { f ->
            if (f.nameWithoutExtension !in keepIds) f.delete()
        }
    }

    /** Decoded images by "id:version", so lists don't decode the same file again and again. */
    private val cache = object : android.util.LruCache<String, ImageBitmap>(24) {}

    fun load(context: Context, playlist: Playlist, sizePx: Int): ImageBitmap? {
        val key = "${playlist.id}:${playlist.artVersion}:${if (sizePx > 300) "big" else "small"}"
        cache.get(key)?.let { return it }
        val f = file(context, playlist.id)
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap() ?: return null
        cache.put(key, bmp)
        return bmp
    }
}

/** A playlist's custom image, or its first song's artwork when it has none. */
@Composable
internal fun PlaylistArtwork(playlist: Playlist, size: Dp, corner: Dp = 6.dp) {
    if (playlist.artVersion == 0L) {
        Artwork(playlist.songIds.firstOrNull(), size, corner)
        return
    }
    val ctx = LocalContext.current
    val sizePx = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val image by produceState<ImageBitmap?>(null, playlist.id, playlist.artVersion) {
        value = withContext(Dispatchers.IO) { runCatching { PlaylistArt.load(ctx, playlist, sizePx) }.getOrNull() }
    }
    Crossfade(targetState = image, animationSpec = tween(250), label = "playlistArt") { bmp ->
        if (bmp != null) {
            Image(
                bmp, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(RoundedCornerShape(corner))
            )
        } else {
            Artwork(playlist.songIds.firstOrNull(), size, corner)
        }
    }
}

/** "12 songs, 47 minutes" or "1 song, 1 hour 5 minutes", for the bottom of a playlist. */
internal fun playlistLengthText(songs: List<Song>): String {
    val count = songCount(songs.size)
    val minutes = ((songs.sumOf { it.durationMs.coerceAtLeast(0L) } + 30_000L) / 60_000L).toInt()
    if (songs.isEmpty() || minutes == 0) return count
    val hours = minutes / 60
    val rest = minutes % 60
    val mins = if (rest == 1) "1 minute" else "$rest minutes"
    val length = when {
        hours == 0 -> mins
        rest == 0 -> if (hours == 1) "1 hour" else "$hours hours"
        else -> (if (hours == 1) "1 hour " else "$hours hours ") + mins
    }
    return "$count, $length"
}

/** Change a playlist's name, description and image. Nothing is saved until Save. */
@Composable
internal fun EditPlaylistDialog(vm: AppViewModel, playlist: Playlist, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(playlist.name) }
    var description by remember { mutableStateOf(playlist.description) }
    var chosen by remember { mutableStateOf<PreparedArt?>(null) }
    var removeArt by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            error = null
            val art = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { prepareArt(it) } }.getOrNull()
            }
            if (art == null) error = "Couldn't load that image. Try another." else { chosen = art; removeArt = false }
            busy = false
        }
    }
    val hasCustom = chosen != null || (playlist.artVersion != 0L && !removeArt)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit playlist") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val picked = chosen?.preview
                    when {
                        picked != null -> Image(
                            picked, contentDescription = "New image", contentScale = ContentScale.Crop,
                            modifier = Modifier.size(96.dp).clip(RoundedCornerShape(8.dp))
                        )
                        removeArt -> Artwork(playlist.songIds.firstOrNull(), 96.dp, corner = 8.dp)
                        else -> PlaylistArtwork(playlist, 96.dp, corner = 8.dp)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            enabled = !busy,
                        ) {
                            Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (hasCustom) "Change image" else "Choose image")
                        }
                        if (hasCustom) {
                            RedTextButton("Use song artwork", fontSize = 14) { chosen = null; removeArt = true }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("Name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = description, onValueChange = { description = it }, label = { Text("Description") },
                    placeholder = { Text("What's this playlist for?") },
                    minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            RedTextButton("Save", enabled = name.isNotBlank() && !busy) {
                vm.lists.editPlaylist(playlist.id, name, description, chosen?.jpeg, removeArt)
                onDismiss()
            }
        },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) }
    )
}
