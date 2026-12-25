package com.linkedplayer.app.ui.parts

import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.linkedplayer.app.library.ArtLoader
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object ArtCache {
    /** Bumped when album art is changed, so every cover reloads. */
    var version by mutableIntStateOf(0)

    fun clear() {
        images.evictAll()
        missing.clear()
        version++
    }

    val images = LruCache<Long, ImageBitmap>(300)
    val missing: MutableSet<Long> = Collections.synchronizedSet(HashSet())
}

@Composable
internal fun Artwork(songId: Long?, size: Dp, corner: Dp = 6.dp) {
    val ctx = LocalContext.current
    val art by produceState<ImageBitmap?>(initialValue = songId?.let { ArtCache.images.get(it) }, songId, ArtCache.version) {
        // Start from this song's cached art (or none), never the previous song's.
        value = songId?.let { ArtCache.images.get(it) }
        if (songId == null || value != null || songId in ArtCache.missing) {
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                ArtLoader.load(ctx, songId, 300)?.asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
        val loaded = value
        if (loaded != null) ArtCache.images.put(songId, loaded) else ArtCache.missing.add(songId)
    }

    Box(
        Modifier.size(size).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(targetState = art, animationSpec = tween(250), label = "art") { bmp ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (bmp != null) {
                    Image(bmp, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Secondary, modifier = Modifier.size(size * 0.45f))
                }
            }
        }
    }
}
