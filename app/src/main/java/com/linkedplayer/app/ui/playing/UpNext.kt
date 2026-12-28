package com.linkedplayer.app.ui.playing

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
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
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.playedAgo
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.playList
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.player.byHand
import com.linkedplayer.app.player.handQueueEnd
import com.linkedplayer.app.player.putInQueue
import com.linkedplayer.app.player.queuedByHand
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
import com.linkedplayer.shared.HandQueue
import com.linkedplayer.shared.QueueLink
import kotlinx.coroutines.delay
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** One row in Up Next. [uid] stays the same while rows are dragged around. [byHand]: it's in the Queue. */
private data class QueueRow(val uid: Int, val item: MediaItem, val byHand: Boolean) {
    val songId: Long? get() = item.mediaId.toLongOrNull()
}

/** The titles between the songs, which a dragged song can pass too. */
private const val TOP = "queueHeader"
private const val QUEUE = "queueTitle"
private const val CONTINUE = "continueTitle"

/**
 * The songs after the playing one (the whole Queue, and up to 200 of Continue Playing): dragged, removed, played, or picked to link them. First what's left of
 * the playing linked group, then the Queue, then Continue Playing ([HandQueue]).
 */
@Stable
private class UpNextQueue(private val controller: MediaController?, private val vm: AppViewModel) {
    private val first = (controller?.currentMediaItemIndex ?: 0) + 1
    private fun upcoming(most: Int) = controller?.run { (first until minOf(mediaItemCount, first + most)).map(::getMediaItemAt) }.orEmpty()
    var rows by mutableStateOf(upcoming(200 + (controller?.handQueueEnd ?: 0)).mapIndexed { i, item -> QueueRow(i, item, item.byHand) })
        private set
    val parts by derivedStateOf { HandQueue.parts(listOf(false) + rows.map { it.byHand }, 0) }
    /** The rows picked so far, in the order they were tapped. */
    val picked = mutableStateListOf<Int>()
    private var changing = false

    /** Whether the player's list was changed by something else than these rows. */
    fun outdated() = !changing && controller != null &&
        (controller.currentMediaItemIndex + 1 != first || upcoming(rows.size).map { it.mediaId to it.byHand } != rows.map { it.item.mediaId to it.byHand })

    /** Moves the row at [from] to [to], into the Queue or out of it, here and in the player. */
    private fun move(from: Int, to: Int, byHand: Boolean) {
        val row = rows[from]
        val item = row.item.byHand(byHand)
        rows = rows.toMutableList().apply { removeAt(from); add(to, row.copy(item = item, byHand = byHand)) }
        changing = true
        if (byHand != row.byHand) controller?.replaceMediaItem(first + from, item)
        if (from != to) controller?.moveMediaItem(first + from, first + to)
        changing = false
    }

    /** Moves row [uid] to where [target] is (a song or a title); false when that changes nothing. */
    fun drag(uid: Any?, target: Any?): Boolean {
        val from = rows.indexOfFirst { it.uid == uid }
        if (from < 0) return false
        val row = when (target) {
            TOP -> 0
            QUEUE -> parts.lead
            CONTINUE -> parts.lead + parts.queued + 1
            else -> rows.indexOfFirst { it.uid == target }.let { if (it < 0) return false else HandQueue.row(parts, it) }
        }
        val at = HandQueue.landing(parts, from, row)
        if (at.to == from && at.byHand == rows[from].byHand) return false
        move(from, at.to, at.byHand)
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
        // They all go where the first one is: in the Queue, or in Continue Playing.
        val byHand = rows[at[0]].byHand
        QueueLink.moves(rows.size, at).forEach { (from, to) -> move(from, to, byHand) }
        rows.forEachIndexed { i, row -> if (row.uid in picked && row.byHand != byHand) move(i, i, byHand) }
        picked.clear()
    }

    /** Empties the Queue; Continue Playing stays. The songs that were in it, to put them [back]. */
    fun clear(): List<MediaItem> {
        val songs = controller?.queuedByHand.orEmpty()
        val start = first + parts.lead
        controller?.removeMediaItems(start, start + songs.size)
        return songs
    }

    fun back(songs: List<MediaItem>) { controller?.putInQueue(songs, next = true) }

    /** The playing song and everything after it, as a new playlist. */
    fun save(name: String) {
        val c = controller ?: return
        vm.lists.createPlaylist(name, (c.currentMediaItemIndex until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() })
    }
}

private class HistoryRow(val uid: Int, val at: Long, val song: Song)

/**
 * What plays after this song, with History above it, like Apple Music: the Queue (songs added by hand), then
 * Continue Playing. It opens there, and scrolling up shows what played before.
 */
@Composable
internal fun UpNext(ui: PlayerUi, controller: MediaController?, vm: AppViewModel) {
    val ctx = LocalContext.current
    val tick = rememberTick()
    // Read again when the song, queue length or shuffle changes.
    var changes by remember { mutableIntStateOf(0) }
    val queue = remember(ui.index, ui.count, controller, QueueShuffle.version, changes) { UpNextQueue(controller, vm) }
    // The songs just cleared from the Queue, which can come back for a while.
    var cleared by remember { mutableStateOf(emptyList<MediaItem>()) }
    LaunchedEffect(cleared) { if (cleared.isNotEmpty()) { delay(8_000); cleared = emptyList() } }
    // The player can put the Queue in another place without that (going back a song).
    DisposableEffect(controller, queue) {
        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) { if (queue.outdated()) changes++ }
        }
        controller?.addListener(listener)
        onDispose { controller?.removeListener(listener) }
    }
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
        val (lead, queued) = queue.parts
        val clear = { cleared = queue.clear() }
        item(key = TOP) {
            ReorderableItem(dragging, key = TOP) {
                Column(Modifier.padding(top = if (history.isNotEmpty()) 12.dp else 0.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ShuffleToggle(vm, controller, Modifier.weight(1f))
                        RepeatToggle(ui, controller, Modifier.weight(1f))
                    }
                    if (queue.picked.isNotEmpty()) PickedLine(queue)
                    if (cleared.isNotEmpty()) ClearedLine { queue.back(cleared); cleared = emptyList() }
                    when {
                        queued == 0 -> ContinueTitle(playlist?.name, queue)
                        lead == 0 -> QueueTitle(clear)
                        else -> PartTitle("Linked Songs", "They finish before your queue") {}
                    }
                    if (queue.rows.isEmpty()) NothingAfter()
                }
            }
        }
        fun songs(range: IntRange) = items(range.toList(), key = { queue.rows[it].uid }) { i ->
            val row = queue.rows.getOrNull(i) ?: return@items
            ReorderableItem(dragging, key = row.uid) { lifted ->
                val mine = tag(row)
                // The bar doesn't run on past a title.
                fun joined(by: Int) = !lifted && mine != null && i + by in range && tag(queue.rows.getOrNull(i + by))?.groupId == mine.groupId
                QueueSong(row, queue, lifted, bar = { GroupBar(mine?.color, joinTop = joined(-1), joinBottom = joined(1), inset = 8.dp) }) {
                    DragHandle("Drag to reorder", PlayerDim)
                }
            }
        }
        if (queued == 0) songs(queue.rows.indices) else {
            songs(0 until lead)
            if (lead > 0) item(key = QUEUE) { ReorderableItem(dragging, key = QUEUE) { QueueTitle(clear) } }
            songs(lead until lead + queued)
            item(key = CONTINUE) {
                ReorderableItem(dragging, key = CONTINUE) {
                    Column {
                        ContinueTitle(playlist?.name, queue)
                        if (queue.rows.size == lead + queued) NothingAfter()
                    }
                }
            }
            songs(lead + queued until queue.rows.size)
        }
    }
}

@Composable
private fun NothingAfter() = Text("Nothing after this.", color = PlayerDim, fontSize = 15.sp, modifier = Modifier.padding(vertical = 8.dp))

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
            val y = info.visibleItemsInfo.firstOrNull { it.key == TOP }?.offset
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

/** The title of a part of Up Next, with a line under it and what can be done with it. */
@Composable
private fun PartTitle(title: String, detail: String?, action: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (detail != null) Text(detail, color = PlayerDim, fontSize = 14.sp)
        }
        action()
    }

/** "Queue", the songs added by hand, and emptying it. */
@Composable
private fun QueueTitle(clear: () -> Unit) {
    val tick = rememberTick()
    PartTitle("Queue", null) { TextButton(onClick = { tick(); clear() }) { Text("Clear", color = AccentColor) } }
}

/** Said here, as the app's messages are behind Now Playing. */
@Composable
private fun ClearedLine(undo: () -> Unit) {
    val tick = rememberTick()
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.12f)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Queue cleared", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { tick(); undo() }) { Text("Undo", color = Color.White, fontWeight = FontWeight.SemiBold) }
    }
}

/** "Continue Playing", the playlist it comes [from], and saving Up Next as a playlist. */
@Composable
private fun ContinueTitle(from: String?, queue: UpNextQueue) {
    var saving by remember { mutableStateOf(false) }
    PartTitle("Continue Playing", from?.let { "From $it" }) {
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
