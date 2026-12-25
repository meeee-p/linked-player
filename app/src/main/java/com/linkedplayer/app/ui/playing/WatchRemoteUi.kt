package com.linkedplayer.app.ui.playing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.GlassSecondary
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.glass
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.app.watch.WatchRemote
import kotlinx.coroutines.delay

/**
 * A slim bar above the mini player while the watch plays its own music: what's playing, with
 * play/pause and next. Tap it for the full controls and the watch's queue.
 */
@Composable
internal fun WatchBar(onOpen: () -> Unit) {
    val s = WatchRemote.state ?: return
    if (!WatchRemote.showBar) return
    val ctx = LocalContext.current
    val tick = rememberTick()
    Row(
        Modifier.fillMaxWidth().glass(CircleShape).clickable(onClick = onOpen).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Watch, contentDescription = null, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Playing on your watch", fontSize = 11.sp, color = GlassSecondary, fontWeight = FontWeight.SemiBold)
            Text(
                listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" · "),
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = { tick(); WatchRemote.control(ctx, "toggle") }) {
            Icon(if (s.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (s.playing) "Pause on watch" else "Play on watch", tint = MaterialTheme.colorScheme.onBackground)
        }
        IconButton(onClick = { tick(); WatchRemote.control(ctx, "next") }) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next on watch", tint = MaterialTheme.colorScheme.onBackground)
        }
    }
}

/** Full controls for the watch's own playback, and its Up Next. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun WatchRemoteSheet(vm: AppViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val tick = rememberTick()
    // Ask the watch every few seconds while this is open; the bar ticks between answers.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            if (n++ % 6 == 0) WatchRemote.refresh(ctx)
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    fun send(action: String) {
        tick()
        WatchRemote.control(ctx, action)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        val s = WatchRemote.state
        if (s == null || !s.hasSong) {
            Text(
                "Nothing is playing on your watch.", color = Secondary, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(32.dp)
            )
            return@ModalBottomSheet
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Watch, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Playing on your watch", fontSize = 14.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(14.dp))
                    Artwork(s.songId, 200.dp, corner = 10.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(s.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(s.artist, fontSize = 16.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    val fraction = if (s.durationMs > 0) s.positionNow(now).toFloat() / s.durationMs else 0f
                    Box(
                        Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { send("fav") }) {
                            Icon(
                                if (s.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = if (s.favorite) "Remove from Favorite Songs" else "Add to Favorite Songs",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        IconButton(onClick = { send("prev") }, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.FastRewind, contentDescription = "Previous", modifier = Modifier.size(36.dp))
                        }
                        IconButton(onClick = { send("toggle") }, modifier = Modifier.size(72.dp)) {
                            Icon(if (s.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (s.playing) "Pause" else "Play", modifier = Modifier.size(52.dp))
                        }
                        IconButton(onClick = { send("next") }, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.FastForward, contentDescription = "Next", modifier = Modifier.size(36.dp))
                        }
                        Spacer(Modifier.width(56.dp)) // balances the star
                    }
                    Text(
                        "Volume is set on the watch or your headphones.",
                        fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
                    )
                }
            }
            val upcoming = s.queue.drop(1)
            if (upcoming.isNotEmpty()) {
                item {
                    Text("Up Next on watch", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 4.dp))
                }
                itemsIndexed(upcoming) { i, id ->
                    val song = vm.songById(id)
                    Row(
                        Modifier.fillMaxWidth().clickable { send("jump:${i + 1}") }.padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Artwork(id, 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(song?.title ?: "A song not on this phone", fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song?.artist.orEmpty(), fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
