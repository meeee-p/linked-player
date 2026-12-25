package com.linkedplayer.app.ui.playing

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.playList
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.stats.PlayHistory
import com.linkedplayer.app.ui.parts.AccentColor
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.DragGuard
import com.linkedplayer.app.ui.parts.DragHandle
import com.linkedplayer.app.ui.parts.GroupBar
import com.linkedplayer.app.ui.parts.GroupTag
import com.linkedplayer.app.ui.parts.NameDialog
import com.linkedplayer.app.ui.parts.OverCover
import com.linkedplayer.app.ui.parts.PickNumber
import com.linkedplayer.app.ui.parts.groupTagsFor
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.shared.QueueLink
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** One row in Up Next. [uid] stays the same while rows are dragged around. */
private class QueueRow(val uid: Int, val item: MediaItem) {
    val songId: Long? = item.mediaId.toLongOrNull()
}

/** The songs after the playing one (up to 200): dragged, removed, played, or picked to link them. */
@Stable
private class UpNextQueue(private val controller: MediaController?, private val vm: AppViewModel) {
    private val first = (controller?.currentMediaItemIndex ?: 0) + 1
    var rows by mutableStateOf(controller?.run { (first until minOf(mediaItemCount, first + 200)).mapIndexed { i, at -> QueueRow(i, getMediaItemAt(at)) } }.orEmpty())
        private set
    /** The rows picked so far, in the order they were tapped. */
    val picked = mutableStateListOf<Int>()

    /** Moves the row at [from] to [to], here and in the player. */
    private fun move(from: Int, to: Int) {
        rows = rows.toMutableList().apply { add(to, removeAt(from)) }
        controller?.moveMediaItem(first + from, first + to)
    }

    /** Moves row [uid] to where [target] is; false when either isn't a song of the queue. */
    fun drag(uid: Any?, target: Any?): Boolean {
        val from = rows.indexOfFirst { it.uid == uid }
        val to = rows.indexOfFirst { it.uid == target }
        if (from < 0 || to < 0) return false
        move(from, to)
        return true
    }

    fun tap(row: QueueRow) {
        if (DragGuard.blocks()) return // just let go of a drag: not a tap
        if (picked.isNotEmpty()) { if (!picked.remove(row.uid)) picked.add(row.uid) } else controller?.seekTo(first + rows.indexOf(row), 0L)
    }

    fun hold(row: QueueRow) { if (row.uid !in picked) picked.add(row.uid) }

    fun remove(row: QueueRow) { controller?.removeMediaItem(first + rows.indexOf(row)) }

    /** Links the picked songs everywhere, and puts them together in the queue, after the first one picked. */
    fun linkPicked() {
        val at = picked.map { uid -> rows.indexOfFirst { it.uid == uid } }.filter { it >= 0 }
        if (at.size < 2) { vm.showSnack("Select at least 2 songs to link"); return }
        vm.lists.link(at.mapNotNull { rows[it].songId })
        QueueLink.moves(rows.size, at).forEach { (from, to) -> move(from, to) }
        picked.clear()
    }

    /** The playing song and everything after it, as a new playlist. */
    fun save(name: String) {
        val c = controller ?: return
        vm.lists.createPlaylist(name, (c.currentMediaItemIndex until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() })
    }
}

private class HistoryRow(val uid: Int, val at: Long, val song: Song)

/**
 * The queue after the playing song, with History above it, like Apple Music: it opens at the queue,
 * and scrolling up shows what played before.
 */
@Composable
internal fun UpNext(ui: PlayerUi, controller: MediaController?, vm: AppViewModel) {
    val ctx = LocalContext.current
    val tick = rememberTick()
    // Read again when the song, queue length or shuffle changes.
    val queue = remember(ui.index, ui.count, controller, QueueShuffle.version) { UpNextQueue(controller, vm) }
    LaunchedEffect(Unit) { PlayHistory.load(ctx) }
    // The song playing now isn't history yet: it's shown as Now Playing.
    val history = remember(PlayHistory.entries, PlayHistory.current, vm.songs) {
        PlayHistory.entries.filter { it !== PlayHistory.current }.takeLast(100)
            .mapIndexedNotNull { i, e -> vm.songById(e.songId)?.let { HistoryRow(i, e.at, it) } }
    }
    // Link bars, as on the song pages: the queue's playlist links win over library-wide ones.
    val playlist = vm.lists.queuePlaylist
    val tags = remember(vm.lists.groups, playlist, vm.groupArt.colors, vm.settings.artColors) { groupTagsFor(vm, playlist) }
    fun tag(row: QueueRow?): GroupTag? = row?.songId?.let { tags[it] ?: tags[Dedup.canonical(it)] }

    val queueAt = if (history.isEmpty()) 0 else history.size + 1
    val list = rememberLazyListState(initialFirstVisibleItemIndex = queueAt)
    SettleOnQueue(list, queueAt)
    val dragging = rememberReorderableLazyListState(list) { from, to -> if (queue.drag(from.key, to.key)) tick() }
    LazyColumn(Modifier.fillMaxSize().padding(top = 4.dp), state = list) {
        if (history.isNotEmpty()) {
            item(key = "historyHeader") {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("History", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { tick(); PlayHistory.clear(ctx) }) { Text("Clear", color = AccentColor) }
                }
            }
            items(history, key = { "h${it.uid}" }) { h ->
                Row(
                    Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(8.dp)).clickable { controller?.playAgain(h.song) }.graphicsLayer { alpha = 0.7f },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(h.song.id, 44.dp)
                    RowText(h.song.title, h.song.artist + " · " + playedAgo(h.at))
                }
            }
        }
        item(key = "queueHeader") {
            Column(Modifier.padding(top = if (history.isNotEmpty()) 12.dp else 0.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ShuffleToggle(vm, controller, Modifier.weight(1f))
                    RepeatToggle(ui, controller, Modifier.weight(1f))
                }
                QueueTitle(playlist?.name, queue)
                if (queue.picked.isNotEmpty()) PickedLine(queue)
                if (queue.rows.isEmpty()) Text("Nothing else in the queue.", color = PlayerDim, fontSize = 15.sp, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
        itemsIndexed(queue.rows, key = { _, row -> row.uid }) { i, row ->
            ReorderableItem(dragging, key = row.uid) { lifted ->
                val mine = tag(row)
                fun joined(by: Int) = !lifted && mine != null && tag(queue.rows.getOrNull(i + by))?.groupId == mine.groupId
                QueueSong(row, queue, lifted, bar = { GroupBar(mine?.color, joinTop = joined(-1), joinBottom = joined(1), inset = 8.dp) }) {
                    DragHandle("Drag to reorder", PlayerDim)
                }
            }
        }
    }
}

/** Plays a song from History again now, without losing the rest of the queue. */
private fun MediaController.playAgain(song: Song) {
    if (mediaItemCount == 0) { playList(listOf(song)); return }
    addMediaItem(currentMediaItemIndex + 1, song.toMediaItem())
    seekToNextMediaItem()
    play()
}

@Composable
private fun QueueSong(row: QueueRow, queue: UpNextQueue, lifted: Boolean, bar: @Composable () -> Unit, handle: @Composable () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val lift by animateDpAsState(if (lifted) 8.dp else 0.dp, label = "lift")
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().height(56.dp).shadow(lift, shape).background(if (lifted) Color.White.copy(alpha = 0.12f) else Color.Transparent, shape)
            .combinedClickable(onClick = { queue.tap(row) }, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); queue.hold(row) }),
        verticalAlignment = Alignment.CenterVertically
    ) {
        bar()
        Spacer(Modifier.width(8.dp))
        Box(contentAlignment = Alignment.Center) {
            Artwork(row.songId, 44.dp)
            val n = queue.picked.indexOf(row.uid)
            if (n >= 0) OverCover(44.dp) { PickNumber(n + 1, 24.dp, 12) }
        }
        RowText(row.item.mediaMetadata.title?.toString().orEmpty(), row.item.mediaMetadata.artist?.toString().orEmpty())
        IconButton(onClick = { queue.remove(row) }) {
            Icon(Icons.Filled.RemoveCircleOutline, contentDescription = "Remove from queue", tint = PlayerDim)
        }
        handle()
    }
}

@Composable
private fun RowScope.RowText(title: String, detail: String) = Column(Modifier.weight(1f).padding(start = 12.dp)) {
    Text(title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(detail, color = PlayerDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * Between History and the queue, the list settles on the queue (its header is item [queueAt]): when you scroll
 * from History towards the queue and let go near it, or pull a little History into view from the
 * queue and let go. Same as the iPhone.
 */
@Composable
private fun SettleOnQueue(list: LazyListState, queueAt: Int) {
    val tick = rememberTick()
    LaunchedEffect(list, queueAt) {
        if (queueAt == 0) return@LaunchedEffect
        var startedAt: Int? = null
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            val info = list.layoutInfo
            val y = info.visibleItemsInfo.firstOrNull { it.key == "queueHeader" }?.offset
            if (scrolling) { startedAt = y; return@collect }
            val fromHistory = (startedAt ?: 0) > 4
            startedAt = null
            val height = info.viewportSize.height
            if (y != null && ((y > 4 && y < height / 2) || (fromHistory && y < -4 && y > -height * 35 / 100))) {
                list.animateScrollToItem(queueAt)
                tick()
            }
        }
    }
}

/** Shuffle / repeat: a wide rounded button, light when on. */
@Composable
private fun QueueToggle(on: Boolean, icon: ImageVector, description: String, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val tick = rememberTick()
    Box(
        modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = if (on) 0.8f else 0.14f))
            .combinedClickable(onClick = { tick(); onClick() }, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = description, tint = if (on) Color.Black.copy(alpha = 0.75f) else Color.White) }
}

/** Shuffle on or off; holding it chooses plain or smart shuffle. */
@Composable
private fun ShuffleToggle(vm: AppViewModel, controller: MediaController?, modifier: Modifier) {
    val tick = rememberTick()
    var menu by remember { mutableStateOf(false) }
    val on = QueueShuffle.on

    @Composable
    fun Item(title: String, detail: String?, icon: ImageVector, chosen: Boolean, action: () -> Unit) = DropdownMenuItem(
        text = {
            Column {
                Text(title)
                if (detail != null) Text(detail, fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f))
            }
        },
        leadingIcon = { Icon(icon, contentDescription = null) },
        trailingIcon = { if (chosen) Icon(Icons.Filled.Check, contentDescription = "Selected") },
        onClick = { menu = false; tick(); action() },
    )
    Box(modifier) {
        QueueToggle(
            on, if (on && vm.settings.smartShuffle) Icons.Filled.AutoAwesome else Icons.Filled.Shuffle, if (on) "Shuffle on" else "Shuffle off", onLongClick = { menu = true }
        ) { if (on) QueueShuffle.turnOff(vm, controller) else QueueShuffle.shuffle(vm, controller, smart = vm.settings.smartShuffle) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Item("Shuffle", "Random order. Linked songs stay together.", Icons.Filled.Shuffle, on && !vm.settings.smartShuffle) {
                QueueShuffle.shuffle(vm, controller, smart = false)
            }
            Item("Smart shuffle", "Spreads artists out and favors songs you haven't heard in a while.", Icons.Filled.AutoAwesome, on && vm.settings.smartShuffle) {
                QueueShuffle.shuffle(vm, controller, smart = true)
            }
            if (on) {
                HorizontalDivider()
                Item("Shuffle off", null, Icons.Filled.Close, false) { QueueShuffle.turnOff(vm, controller) }
            }
        }
    }
}

/** Repeat: off → all → one. */
@Composable
private fun RepeatToggle(ui: PlayerUi, controller: MediaController?, modifier: Modifier) {
    val (description, next) = when (ui.repeatMode) {
        Player.REPEAT_MODE_ONE -> "Repeat one" to Player.REPEAT_MODE_OFF
        Player.REPEAT_MODE_ALL -> "Repeat all" to Player.REPEAT_MODE_ONE
        else -> "Repeat off" to Player.REPEAT_MODE_ALL
    }
    QueueToggle(
        ui.repeatMode != Player.REPEAT_MODE_OFF, if (ui.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, description, modifier
    ) { controller?.repeatMode = next }
}

/** "Continue Playing", the playlist it comes [from], and saving it as a playlist. */
@Composable
private fun QueueTitle(from: String?, queue: UpNextQueue) {
    var saving by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Continue Playing", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (from != null) Text("From $from", color = PlayerDim, fontSize = 14.sp)
        }
        ToggleChip(on = false, onClick = { saving = true }) {
            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Save Up Next as a playlist", tint = PlayerDim)
        }
    }
    if (saving) NameDialog(
        "Save as playlist", "Save", "Playlist name", note = "The playing song and everything after it, in this order.", onDismiss = { saving = false }, onName = queue::save
    )
}

/** While songs of the queue are picked: how many, and linking them. */
@Composable
private fun PickedLine(queue: UpNextQueue) = Row(
    Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.12f)).padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    TextButton(onClick = { queue.picked.clear() }) { Text("Cancel", color = Color.White) }
    Text("${queue.picked.size} selected", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
    TextButton(onClick = queue::linkPicked) {
        Icon(Icons.Filled.Link, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Link", color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}
