package com.linkedplayer.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A cover found online. */
internal data class ArtResult(val title: String, val artist: String, val smallUrl: String, val bigUrl: String)

/** Finds album covers with Apple's public iTunes Search API (no account or key needed). */
internal object ArtSearch {
    fun search(query: String): List<ArtResult> {
        val url = "https://itunes.apple.com/search?entity=album&limit=15&term=" + URLEncoder.encode(query, "UTF-8")
        val json = JSONObject(String(download(url), Charsets.UTF_8))
        val results = json.optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val o = results.getJSONObject(i)
            val small = o.optString("artworkUrl100")
            if (small.isBlank()) null
            else ArtResult(
                title = o.optString("collectionName"),
                artist = o.optString("artistName"),
                smallUrl = small,
                bigUrl = small.replace("100x100bb", "1000x1000bb"),
            )
        }
    }

    fun download(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "LinkedPlayer/1.0 (Android)")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }
}

/** Cover art ready to save: JPEG bytes and size. */
internal class PreparedArt(val jpeg: ByteArray, val width: Int, val height: Int) {
    val preview: ImageBitmap? = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap()
}

/** Decodes any image, shrinks it to fit [maxSide] pixels, and re-encodes it as JPEG. */
internal fun prepareArt(bytes: ByteArray, maxSide: Int = 1000): PreparedArt? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: return null
    val scale = minOf(1f, maxSide.toFloat() / maxOf(decoded.width, decoded.height))
    val bitmap = if (scale < 1f) {
        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
    } else decoded
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
    return PreparedArt(out.toByteArray(), bitmap.width, bitmap.height)
}

@Composable
private fun RemoteImage(url: String, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = ArtSearch.download(url)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/**
 * Pick new cover art for an album: search online, or choose an image from the phone.
 * [onSave] gets the prepared art; the caller writes it into the album's files.
 */
@Composable
internal fun ArtworkDialog(album: Album, onDismiss: () -> Unit, onSave: (PreparedArt) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val startQuery = listOf(album.artist, album.title)
        .filter { it != UNKNOWN_ARTIST && it != UNKNOWN_ALBUM }
        .joinToString(" ")
    var query by remember { mutableStateOf(startQuery) }
    var results by remember { mutableStateOf<List<ArtResult>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<PreparedArt?>(null) }

    fun runSearch() {
        if (query.isBlank()) return
        scope.launch {
            busy = true
            error = null
            results = try {
                withContext(Dispatchers.IO) { ArtSearch.search(query.trim()) }
            } catch (e: Exception) {
                error = "Couldn't search. Check your internet connection."
                emptyList()
            }
            busy = false
        }
    }

    fun choose(load: () -> ByteArray?) {
        scope.launch {
            busy = true
            error = null
            val art = withContext(Dispatchers.IO) { runCatching { load()?.let { prepareArt(it) } }.getOrNull() }
            if (art == null) error = "Couldn't load that image. Try another." else chosen = art
            busy = false
        }
    }

    LaunchedEffect(Unit) { runSearch() }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) choose { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (chosen == null) "Album artwork" else "Use this artwork?") },
        text = {
            val picked = chosen
            if (picked != null) {
                Column(Modifier.fillMaxWidth()) {
                    picked.preview?.let {
                        Image(
                            it, contentDescription = "New artwork",
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
                            contentScale = ContentScale.Crop
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        (if (album.songs.size == 1) "Saved into the song on \"${album.title}\"." else "Saved into all ${album.songs.size} songs on \"${album.title}\"."),
                        fontSize = 13.sp, color = Secondary
                    )
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Choose from photos")
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Or search online", fontSize = 13.sp, color = Secondary)
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text("Artist and album") },
                        trailingIcon = {
                            IconButton(onClick = { runSearch() }) {
                                Icon(Icons.Filled.Search, contentDescription = "Search")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                    val list = results
                    if (list != null && list.isEmpty() && !busy && error == null) {
                        Text("No covers found. Try different words.", fontSize = 13.sp, color = Secondary)
                    }
                    if (!list.isNullOrEmpty()) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier.fillMaxWidth().height(300.dp).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(list) { r ->
                                Column(Modifier.clickable { choose { ArtSearch.download(r.bigUrl) } }) {
                                    RemoteImage(r.smallUrl, Modifier.fillMaxWidth().aspectRatio(1f))
                                    Text(r.title, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val picked = chosen
            if (picked != null) RedTextButton("Save") { onSave(picked) }
        },
        dismissButton = {
            if (chosen != null) RedTextButton("Back") { chosen = null }
            else RedTextButton("Cancel", onClick = onDismiss)
        }
    )
}
