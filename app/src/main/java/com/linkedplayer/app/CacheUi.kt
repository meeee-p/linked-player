package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every streamed song saved in the song cache, most recently played first, with its size. */
@Composable
internal fun CacheSongsDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<StreamCache.Entry>?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        entries = withContext(Dispatchers.IO) { StreamCache.entries(ctx) }
    }

    fun remove(ids: List<Long>) {
        scope.launch {
            withContext(Dispatchers.IO) { ids.forEach { StreamCache.remove(ctx, it) } }
            vm.server.refreshCacheUsage()
            version++
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Close") }
                    Spacer(Modifier.weight(1f))
                    val list = entries
                    if (!list.isNullOrEmpty()) {
                        RedTextButton("Clear all") { remove(list.map { it.songId }) }
                    }
                }
                LargeTitle("Songs in the Cache")
                val list = entries
                when {
                    list == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                    list.isEmpty() -> Text(
                        "Nothing yet. Songs you stream are saved here as they play (and the next ones, if Load ahead is on), " +
                            "so playing them again uses no data.",
                        color = Secondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                    else -> {
                        val total = list.sumOf { it.bytes }
                        Text(
                            "${songCount(list.size)} · ${sizeText(total)}" +
                                (if (vm.server.cacheSizeMb == 0) " (no limit). " else " of ${sizeText(vm.server.cacheSizeMb * 1024L * 1024L)}. ") +
                                "These are temporary copies of streamed songs, not downloads. When the cache is full " +
                                "(with no limit: when the phone has less than 2 GB free), " +
                                "the songs you played longest ago make room automatically.",
                            color = Secondary, fontSize = 13.sp,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp).animateContentSize()
                        )
                        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                            items(list, key = { it.songId }) { e ->
                                val song = vm.songById(e.songId)
                                CacheRow(
                                    e, song,
                                    onRemove = { remove(listOf(e.songId)) },
                                )
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheRow(e: StreamCache.Entry, song: Song?, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(e.songId, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song?.title ?: "A song not in your library now", fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val fraction = e.fraction
            val saved = when {
                fraction == null -> null
                fraction >= 0.995f -> null
                else -> "${(fraction * 100).toInt()}% saved"
            }
            val detail = listOfNotNull(
                song?.artist,
                sizeText(e.bytes),
                e.qualities.joinToString(", ") { it.label },
                saved,
            ).joinToString(" · ")
            Text(detail, fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreHoriz, contentDescription = "More options", tint = Secondary)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Remove from cache", fontWeight = FontWeight.Normal) },
                    onClick = { menu = false; onRemove() }
                )
            }
        }
    }
}
