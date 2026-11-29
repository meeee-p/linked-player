package com.linkedplayer.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.io.File
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Album art: from the server (getCoverArt) or the PC's files (embedded, or cover.jpg beside them),
 * kept on disk (cache\covers) and in memory, a few downloads at a time.
 */
object ArtLoader {
    private val memory = object : LinkedHashMap<String, ImageBitmap>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 400
    }
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val gate = Semaphore(6)
    // "covers2": the first version could mix up covers of different albums with the same name.
    private val dir by lazy { File(Files.cacheDir, "covers2").apply { mkdirs() } }

    /** A PC song's cover is its own album's (by folder); a server song's is the server's cover id. */
    private fun keyOf(s: Song, size: Int): String = (if (s.isLocal) s.albumId else s.coverArt ?: s.albumId) + "@" + size

    fun cached(s: Song, size: Int): ImageBitmap? = synchronized(memory) { memory[keyOf(s, size)] }

    suspend fun load(s: Song, size: Int): ImageBitmap? {
        val key = keyOf(s, size)
        synchronized(memory) { memory[key] }?.let { return it }
        if (key in missing) return null
        val bytes = gate.withPermit { withContext(Dispatchers.IO) { fetch(s, size, key) } }
        val img = bytes?.let { runCatching { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() }.getOrNull() }
        if (img == null) { missing += key; return null }
        synchronized(memory) { memory[key] = img }
        return img
    }

    private suspend fun fetch(s: Song, size: Int, key: String): ByteArray? {
        // Named by a hash of the whole key: cutting long keys short made different covers share a file.
        val file = File(dir, Subsonic.md5(key) + ".img")
        if (file.isFile) return runCatching { file.readBytes() }.getOrNull()
        // A PC song: the cover in its file (or folder) first, the server's copy's cover if there's none.
        val local = s.path?.let { LocalMusic.artwork(it) }
        val bytes = local ?: App.coverUrl(s, size)?.let { url ->
            runCatching {
                val res = Subsonic.http.sendAsync(HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()).await()
                res.body().takeIf { res.statusCode() in 200..299 && it.size > 100 }
            }.getOrNull()
        } ?: return null
        runCatching { file.writeBytes(bytes) }
        return bytes
    }

    fun decodeBase64(art: String): ImageBitmap? = runCatching { SkiaImage.makeFromEncoded(Base64.getDecoder().decode(art)).toComposeImageBitmap() }.getOrNull()
}

@Composable
fun Artwork(song: Song?, size: Dp, corner: Dp = 6.dp, modifier: Modifier = Modifier, pixels: Int = 300) {
    var img by remember(song?.id, pixels) { mutableStateOf(song?.let { ArtLoader.cached(it, pixels) }) }
    LaunchedEffect(song?.id, pixels) { if (img == null && song != null) img = ArtLoader.load(song, pixels) }
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val i = img
        if (i != null) Image(i, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        else Icon(Icons.Filled.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), modifier = Modifier.size(size * 0.4f))
    }
}

/** A playlist's cover: its own image, or the first song's cover. */
@Composable
fun PlaylistArt(p: Playlist, size: Dp, corner: Dp = 8.dp) {
    val own = remember(p.art) { p.art?.let { ArtLoader.decodeBase64(it) } }
    if (own != null) {
        Image(own, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(RoundedCornerShape(corner)))
    } else Artwork(p.songIds.firstNotNullOfOrNull { App.song(it) }, size, corner)
}
