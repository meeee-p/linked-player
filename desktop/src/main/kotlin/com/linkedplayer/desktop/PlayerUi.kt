package com.linkedplayer.desktop

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// ---------------- The player bar (top, like Apple Music for Windows) ----------------

@Composable
fun PlayerBar() {
    val s = Player.current
    Row(Modifier.fillMaxWidth().height(100.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        // Shuffle, previous, play/pause, next, repeat
        IconButton(onClick = { Player.changeShuffle(if (Player.shuffle == QueueShuffle.Off) (if (App.smartShuffle) QueueShuffle.Smart else QueueShuffle.Shuffle) else QueueShuffle.Off) }) {
            Icon(if (Player.shuffle == QueueShuffle.Smart) Icons.Filled.AutoAwesome else Icons.Filled.Shuffle, "Shuffle", tint = if (Player.shuffle != QueueShuffle.Off) MaterialTheme.colorScheme.primary else Secondary)
        }
        IconButton(onClick = { Player.previous() }) { Icon(Icons.Filled.FastRewind, "Previous", modifier = Modifier.size(28.dp)) }
        IconButton(onClick = { Player.toggle() }, modifier = Modifier.size(48.dp)) {
            Icon(if (Player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (Player.playing) "Pause" else "Play", modifier = Modifier.size(36.dp))
        }
        IconButton(onClick = { Player.next() }) { Icon(Icons.Filled.FastForward, "Next", modifier = Modifier.size(28.dp)) }
        IconButton(onClick = { Player.cycleRepeat() }) {
            Icon(if (Player.repeatMode == RepeatMode.One) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Repeat", tint = if (Player.repeatMode != RepeatMode.Off) MaterialTheme.colorScheme.primary else Secondary)
        }
        Spacer(Modifier.width(16.dp))
        // The "now playing" box: cover, title, artist, progress.
        Row(
            Modifier.weight(1f).height(80.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.clickable(enabled = s != null) { Nav.nowPlaying = true }) { Artwork(s, 80.dp, 8.dp, pixels = 200) }
            Spacer(Modifier.width(14.dp))
            // Explicit line heights: the default (24 sp per line) pushed the times out of the box.
            Column(Modifier.weight(1f).fillMaxHeight().padding(top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
                if (s == null) {
                    Text("Not Playing", color = Secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().fillMaxHeight().wrapContentHeight())
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${s.artist} — ${s.album}", fontSize = 12.sp, lineHeight = 16.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { Nav.open(Route.AlbumPage(s.albumId)) })
                        }
                        IconButton(onClick = { App.toggleFavorite(s) }, modifier = Modifier.size(26.dp)) {
                            Icon(if (App.isFavorite(s)) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = if (App.isFavorite(s)) MaterialTheme.colorScheme.primary else Secondary, modifier = Modifier.size(18.dp))
                        }
                        ContextMenuArea(items = { songMenu(s, Player.playlistId) + playerTools() }) {
                            Icon(Icons.Filled.MoreHoriz, "More (right-click)", tint = Secondary, modifier = Modifier.size(20.dp))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatTime(Player.position), fontSize = 11.sp, lineHeight = 14.sp, color = Secondary, modifier = Modifier.width(40.dp))
                        FlatBar(
                            value = (Player.position / Player.duration.coerceAtLeast(1.0)).toFloat(),
                            loaded = if (Player.source == SongSource.Streaming) (Player.buffered / Player.duration.coerceAtLeast(1.0)).toFloat() else null,
                            modifier = Modifier.weight(1f),
                            onEnd = { Player.seek(it * Player.duration) },
                        )
                        Text("-" + formatTime((Player.duration - Player.position).coerceAtLeast(0.0)), fontSize = 11.sp, lineHeight = 14.sp, color = Secondary, textAlign = TextAlign.End, modifier = Modifier.width(46.dp))
                    }
                }
            }
        }
        Spacer(Modifier.width(16.dp))
        // Volume (the device's own volume in bit-perfect mode), Up Next.
        Icon(Icons.AutoMirrored.Filled.VolumeDown, null, tint = Secondary.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
        if (Player.bitPerfect) {
            Text("Bit-perfect", fontSize = 11.sp, color = Secondary, modifier = Modifier.width(110.dp).padding(horizontal = 6.dp), textAlign = TextAlign.Center)
        } else {
            FlatBar((Player.volume / 100).toFloat(), modifier = Modifier.width(110.dp).padding(horizontal = 6.dp), subtle = true, onChange = { Player.changeVolume(it * 100.0) })
        }
        Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = Secondary.copy(alpha = 0.6f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        IconButton(onClick = { Nav.toggleUpNext() }) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, "Up Next", tint = if (Nav.showUpNext) MaterialTheme.colorScheme.primary else Secondary)
        }
    }
}

/** Sleep timer and A–B loop, in the player's right-click menu. */
fun playerTools(): List<androidx.compose.foundation.ContextMenuItem> = buildList {
    val item = { label: String, f: () -> Unit -> androidx.compose.foundation.ContextMenuItem(label, f) }
    if (Player.sleepAt != null || Player.sleepAtEndOfSong) add(item("Turn Off Sleep Timer") { Player.cancelSleep(); App.showSnack("Sleep timer off") })
    listOf(15, 30, 45, 60, 90).forEach { m -> add(item("Sleep in ${if (m < 60) "$m minutes" else if (m == 60) "1 hour" else "1½ hours"}") { Player.sleep(m); App.showSnack("Music will stop in $m minutes") }) }
    add(item("Sleep at End of Song") { Player.sleepAtEndOfThisSong(); App.showSnack("Music will stop after this song") })
    add(item(when { Player.loopA == null -> "Loop from Here (A–B)"; Player.loopB == null -> "End Loop Here"; else -> "Turn Off Loop" }) { Player.setLoopPoint() })
}

/** A flat bar you click or drag (no knob), thicker while dragging, like Apple Music's. */
@Composable
fun FlatBar(value: Float, modifier: Modifier = Modifier, loaded: Float? = null, subtle: Boolean = false, onChange: (Float) -> Unit = {}, onEnd: (Float) -> Unit = {}) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val thickness by animateDpAsState(if (dragging != null) 8.dp else if (subtle) 4.dp else 5.dp)
    val shown = dragging ?: value
    val base = MaterialTheme.colorScheme.onBackground
    BoxWithConstraints(
        modifier.height(20.dp)
            .pointerInput(Unit) {
                detectTapGestures { o -> val f = (o.x / size.width).coerceIn(0f, 1f); onChange(f); onEnd(f) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { onEnd(it) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { c, _ ->
                    val f = (c.position.x / size.width).coerceIn(0f, 1f)
                    dragging = f
                    onChange(f)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.fillMaxWidth().height(thickness).clip(RoundedCornerShape(50)).background(base.copy(alpha = 0.12f))) {
            if (loaded != null && loaded > 0f) Box(Modifier.fillMaxWidth(loaded.coerceIn(0f, 1f)).fillMaxHeight().background(base.copy(alpha = 0.12f)))
            Box(Modifier.fillMaxWidth(shown.coerceIn(0f, 1f)).fillMaxHeight().background(if (dragging != null) MaterialTheme.colorScheme.primary else base.copy(alpha = if (subtle) 0.4f else 0.6f)))
        }
    }
}

/** "FLAC · 44.1 kHz" and where it plays from; tap for details. */
@Composable
fun QualityLine(s: Song) {
    var details by remember { mutableStateOf(false) }
    val from = Player.playingFrom ?: s
    val text = buildString {
        append(com.linkedplayer.shared.AudioFormat.codec(from.suffix, from.bitDepth, from.bitRate))
        if (Player.streamQuality != null && Player.streamQuality != StreamQuality.Original) { clear(); append("MP3 · ${Player.streamQuality!!.kbps}") }
        else if (from.bitDepth > 0 && from.sampleRate > 0) append(" · ${from.bitDepth}/${from.sampleRate / 1000.0}".replace(".0", ""))
        else if (from.bitRate > 0) append(" · ${from.bitRate}")
    }
    val color = when {
        Player.streamQuality != null && Player.streamQuality != StreamQuality.Original -> Color(0xFF34C759)
        App.isLossless(from) -> Color(0xFFFFCC00)
        from.bitRate in 1..159 -> Color(0xFFFF3B30)
        from.bitRate in 160..255 -> Color(0xFFFF9500)
        else -> Color(0xFF34C759)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color,
            modifier = Modifier.border(0.8.dp, color.copy(alpha = 0.6f), RoundedCornerShape(50)).clickable { details = true }.padding(horizontal = 7.dp, vertical = 2.dp))
        Text(Player.source.label + if (Player.bitPerfect) " · Bit-perfect" else "", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Secondary,
            modifier = Modifier.border(0.8.dp, Secondary.copy(alpha = 0.5f), RoundedCornerShape(50)).padding(horizontal = 7.dp, vertical = 2.dp))
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text("Audio Quality") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(com.linkedplayer.shared.AudioFormat.describe(com.linkedplayer.shared.AudioFormat.codec(from.suffix, from.bitDepth, from.bitRate)))
                if (from.bitRate > 0) Text("Bit rate: ${from.bitRate} kbps")
                if (from.sampleRate > 0) Text("Sample rate: ${from.sampleRate} Hz")
                if (from.bitDepth > 0) Text("Bit depth: ${from.bitDepth}-bit")
                if (Player.formatInfo.isNotBlank()) Text("Decoded: ${Player.formatInfo}")
                if (Player.outputInfo.isNotBlank()) Text("To the device: ${Player.outputInfo}")
                if (from.id != s.id) Text("This PC's copy is compressed, so the server's lossless copy is playing.")
                Text(when (Player.source) {
                    SongSource.Streaming -> if (Player.streamQuality == StreamQuality.Original) "Streaming the original file." else "Streaming as MP3 (the server converts it)."
                    SongSource.Downloaded -> "Playing the downloaded file."
                    SongSource.Local -> "Playing the file on this PC."
                }, color = Secondary)
                if (Player.bitPerfect) Text("Bit-perfect: the app has the device to itself (WASAPI exclusive) and sends the samples untouched.", color = Secondary)
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text("OK") } },
    )
}

// ---------------- Now Playing (full window) ----------------

@Composable
fun NowPlayingView() {
    val s = Player.current
    var bg by remember(s?.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(s?.id) { bg = s?.let { ArtLoader.load(it, 300) } }
    Box(Modifier.fillMaxSize().background(Color(0xFF1C1C1E)).clickable(enabled = false) {}) {
        bg?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(80.dp)) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.55f)))))
        IconButton(onClick = { Nav.nowPlaying = false }, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) {
            Icon(Icons.Filled.KeyboardArrowDown, "Close", tint = Color.White, modifier = Modifier.size(32.dp))
        }
        MaterialTheme(colorScheme = darkColorScheme(primary = App.accent.color, onBackground = Color.White, onSurfaceVariant = Color.White.copy(alpha = 0.65f))) {
            Row(Modifier.fillMaxSize().padding(48.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    val side = minOf(maxWidth, maxHeight * 0.62f)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Artwork(s, side, 14.dp, pixels = 1000)
                        Spacer(Modifier.height(24.dp))
                        Column(Modifier.width(side)) {
                            Text(s?.title ?: "Not Playing", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(s?.artist ?: "", color = Color.White.copy(alpha = 0.65f), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(12.dp))
                            FlatBar((Player.position / Player.duration.coerceAtLeast(1.0)).toFloat(),
                                loaded = if (Player.source == SongSource.Streaming) (Player.buffered / Player.duration.coerceAtLeast(1.0)).toFloat() else null,
                                onEnd = { Player.seek(it * Player.duration) })
                            Box(Modifier.fillMaxWidth()) {
                                Text(formatTime(Player.position), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterStart))
                                if (s != null) Box(Modifier.align(Alignment.Center)) { QualityLine(s) }
                                Text("-" + formatTime((Player.duration - Player.position).coerceAtLeast(0.0)), color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterEnd))
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { Player.previous() }, modifier = Modifier.size(56.dp)) { Icon(Icons.Filled.FastRewind, "Previous", tint = Color.White, modifier = Modifier.size(40.dp)) }
                                IconButton(onClick = { Player.toggle() }, modifier = Modifier.size(72.dp)) { Icon(if (Player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play/Pause", tint = Color.White, modifier = Modifier.size(60.dp)) }
                                IconButton(onClick = { Player.next() }, modifier = Modifier.size(56.dp)) { Icon(Icons.Filled.FastForward, "Next", tint = Color.White, modifier = Modifier.size(40.dp)) }
                            }
                        }
                    }
                }
                Spacer(Modifier.width(40.dp))
                Surface(color = Color.Black.copy(alpha = 0.2f), shape = RoundedCornerShape(16.dp), modifier = Modifier.width(380.dp).fillMaxHeight()) {
                    UpNextPanel(Modifier.fillMaxSize(), onDark = true)
                }
            }
        }
    }
}

// ---------------- Up Next ----------------

/**
 * The queue: the playing song, Shuffle and Repeat, "Continue Playing" with the songs after it
 * (drag to reorder, × to remove), and History above it (scroll up). Letting go between History and
 * the queue settles back on the queue, as on the phones.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UpNextPanel(modifier: Modifier, onDark: Boolean = false) {
    val history = remember(App.state.history) { App.state.history.takeLast(100).mapNotNull { h -> App.song(h.song)?.let { h to it } } }
    val upNext = Player.upNext
    val anchor = if (history.isEmpty()) 0 else history.size + 1
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = anchor)
    // Keys that stay with a song while it's dragged around (a song can be queued twice).
    var rows by remember(upNext) {
        val seen = HashMap<String, Int>()
        mutableStateOf(upNext.map { s -> val n = (seen[s.id] ?: 0) + 1; seen[s.id] = n; "q${s.id}#$n" to s })
    }
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val f = rows.indexOfFirst { it.first == from.key }
        val t = rows.indexOfFirst { it.first == to.key }
        if (f >= 0 && t >= 0) { rows = rows.toMutableList().apply { add(t, removeAt(f)) }; Player.moveInUpNext(f, t) }
    }
    var naming by remember { mutableStateOf(false) }
    // Linking from Up Next: Link button, click songs in order, then Link in the bar below.
    var picking by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<String>() }
    LaunchedEffect(upNext) { picked.retainAll(rows.map { it.first }) }
    // The mouse wheel scrolls in small steps, so wait until it has been still for a moment, then
    // settle on the queue if it stopped between History and the queue. "Came from History" means
    // History was showing the last time the list was at rest.
    LaunchedEffect(listState, anchor) {
        var restY: Int? = 0
        snapshotFlow { Triple(listState.isScrollInProgress, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }.collectLatest { (scrolling, _, _) ->
            if (scrolling) return@collectLatest
            delay(400)
            val info = listState.layoutInfo
            val y = info.visibleItemsInfo.firstOrNull { it.key == "queueTop" }?.offset
            val start = restY
            restY = y
            if (y == null || history.isEmpty()) return@collectLatest
            val h = info.viewportSize.height
            val cameFromHistory = (start ?: Int.MAX_VALUE) > 4
            if ((y > 4 && y < h / 2) || (cameFromHistory && y < -4 && y > -h * 35 / 100)) {
                listState.animateScrollToItem(anchor)
                restY = 0
            }
        }
    }
    val fg = if (onDark) Color.White else MaterialTheme.colorScheme.onBackground
    val dim = if (onDark) Color.White.copy(alpha = 0.6f) else Secondary
    Column(modifier) {
        Player.current?.let { s ->
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(s, 52.dp, 6.dp, pixels = 150)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title, color = fg, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.artist, color = dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LazyColumn(Modifier.weight(1f), state = listState) {
            if (history.isNotEmpty()) {
                item(key = "historyHeader") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("History", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { App.clearHistory() }) { Text("Clear") }
                    }
                }
                itemsIndexed(history, key = { i, _ -> "h$i" }) { _, (h, s) ->
                    QueueRowView(s, "${s.artist} · ${agoText(h.at)}", fg, dim, dimmed = true, onClick = { Player.play(listOf(s)) })
                }
            }
            item(key = "queueTop") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QueueToggle(Player.shuffle != QueueShuffle.Off, Modifier.weight(1f), {
                            Player.changeShuffle(if (Player.shuffle == QueueShuffle.Off) (if (App.smartShuffle) QueueShuffle.Smart else QueueShuffle.Shuffle) else QueueShuffle.Off)
                        }) { Icon(if (Player.shuffle == QueueShuffle.Smart) Icons.Filled.AutoAwesome else Icons.Filled.Shuffle, "Shuffle") }
                        QueueToggle(Player.repeatMode != RepeatMode.Off, Modifier.weight(1f), { Player.cycleRepeat() }) {
                            Icon(if (Player.repeatMode == RepeatMode.One) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Repeat")
                        }
                    }
                    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Continue Playing", color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            val from = Player.playlistId?.let { id -> if (id == FAVORITES) "Favorite Songs" else App.playlist(id)?.name }
                            if (from != null) Text("From $from", color = dim, fontSize = 13.sp)
                        }
                        IconButton(onClick = { picking = !picking; picked.clear() }, enabled = rows.size >= 2) {
                            Icon(Icons.Filled.Link, "Link songs in Up Next", tint = if (picking) MaterialTheme.colorScheme.primary else dim)
                        }
                        IconButton(onClick = { naming = true }, enabled = Player.current != null) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Save Up Next as a playlist", tint = dim) }
                    }
                    if (rows.isEmpty()) Text(if (Player.repeatMode == RepeatMode.All) "The queue starts again after this song." else "Nothing after this song.", color = dim, fontSize = 13.sp)
                    if (picking) Text("Click the songs to link, in the order they should play.", color = dim, fontSize = 13.sp)
                }
            }
            itemsIndexed(rows, key = { _, r -> r.first }) { i, r ->
                ReorderableItem(reorder, key = r.first) { dragging ->
                    val order = picked.indexOf(r.first)
                    Box(Modifier.background(if (dragging || order >= 0) fg.copy(alpha = 0.08f) else Color.Transparent)) {
                        QueueRowView(r.second, r.second.artist, fg, dim, onClick = {
                            if (!picking) Player.jumpToUpNext(i) else if (order >= 0) picked.remove(r.first) else picked.add(r.first)
                        }, bar = App.group(r.second.id, Player.playlistId)?.let { groupColor(it) }) {
                            if (order >= 0) Box(Modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                                Text("${order + 1}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            IconButton(onClick = { Player.removeFromUpNext(i) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Filled.Close, "Remove", tint = dim, modifier = Modifier.size(16.dp)) }
                            Icon(Icons.Filled.DragHandle, "Drag to reorder", tint = dim, modifier = Modifier.draggableHandle().padding(horizontal = 4.dp))
                        }
                    }
                }
            }
        }
        if (picking) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { picking = false; picked.clear() }) { Text("Cancel") }
                Spacer(Modifier.weight(1f))
                Button(onClick = {
                    Player.linkInUpNext(picked.mapNotNull { k -> rows.indexOfFirst { it.first == k }.takeIf { it >= 0 } })
                    picked.clear(); picking = false
                }, enabled = picked.size >= 2) {
                    Icon(Icons.Filled.Link, null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(if (picked.size >= 2) "Link ${picked.size} Songs" else "Link")
                }
            }
        }
    }
    if (naming) NameDialog("Save Up Next as a Playlist", "Up Next") { name ->
        naming = false
        if (name != null) App.createPlaylist(name, (listOfNotNull(Player.current) + Player.upNext).map { it.id })
    }
}

@Composable
private fun QueueToggle(on: Boolean, modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    val fg = MaterialTheme.colorScheme.onBackground
    Box(
        modifier.height(34.dp).clip(RoundedCornerShape(50)).background(if (on) fg.copy(alpha = 0.8f) else fg.copy(alpha = 0.1f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides if (on) MaterialTheme.colorScheme.background else fg) { content() }
    }
}

@Composable
private fun QueueRowView(s: Song, detail: String, fg: Color, dim: Color, dimmed: Boolean = false, bar: Color? = null, onClick: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(bar ?: Color.Transparent))
        Spacer(Modifier.width(13.dp))
        Artwork(s, 40.dp, 5.dp, pixels = 120)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, color = if (dimmed) dim else fg, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
        Spacer(Modifier.width(8.dp))
    }
}
