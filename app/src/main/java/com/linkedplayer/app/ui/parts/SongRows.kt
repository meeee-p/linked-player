package com.linkedplayer.app.ui.parts

import android.os.SystemClock
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.library.LibraryLinks
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.library.MissingInfo
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.playList
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.library.LibraryPage
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState

// ---------------- A page's songs ----------------

/**
 * The songs of a page, with what its rows share: tapping one plays the list from there (a linked
 * group from its first song), holding one starts picking songs when the page allows it, and swiping
 * one queues it. In a [playlist], its own links count first. [own] are the page's own items in a
 * song's ⋯ menu.
 */
internal class SongRows(
    val page: LibraryPage,
    val songs: List<Song>,
    val tags: Map<Long, GroupTag> = page.tags,
    val playlist: Playlist? = null,
    /** The songs picked so far, in the order they were tapped (that's the order they link in). */
    val picked: SnapshotStateList<Long> = SnapshotStateList(),
    val canPick: Boolean = false,
    val onAlbumPage: Boolean = false,
    val own: (Song) -> List<MenuItem> = { emptyList() },
) {
    val picking: Boolean get() = picked.isNotEmpty()

    /** Plays the list from [index]; [here]: from exactly that song, also when it's inside a linked group. */
    fun play(index: Int, here: Boolean = false) {
        val links = if (here) emptyList() else playlist?.groups.orEmpty().map { it.songIds } + LibraryLinks.groups
        page.controller?.playList(songs, index, links, playlist)
        if (playlist != null) QueueShuffle.fromPlaylist(playlist.id)
    }

    fun tap(index: Int) {
        if (DragGuard.blocks()) return // just let go of a drag: not a tap
        if (picking) songs[index].id.let { if (!picked.remove(it)) picked.add(it) } else play(index)
    }

    fun hold(index: Int) { songs[index].id.let { if (canPick && it !in picked) picked.add(it) } }

    /** Whether row [index] is in the same linked group as the one [by] rows further. */
    fun joined(index: Int, by: Int): Boolean {
        val group = tags[songs[index].id]?.groupId ?: return false
        return songs.getOrNull(index + by)?.let { tags[it.id]?.groupId } == group
    }
}

/** The songs picked on a page, forgotten when you go back (which first ends the picking). */
@Composable
internal fun rememberPicked(): SnapshotStateList<Long> {
    val picked = remember { mutableStateListOf<Long>() }
    PageBackHandler(enabled = picked.isNotEmpty()) { picked.clear() }
    return picked
}

/**
 * One song of a page: its cover (or [trackNumber]), title, marks and ⋯ menu, with the link's bar at
 * the left. [subtitle] replaces "artist · album"; [handle] is what drags it, after the menu.
 */
@Composable
internal fun SongRow(
    rows: SongRows,
    index: Int,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trackNumber: Int? = null,
    joined: Boolean = true,
    onClick: () -> Unit = { rows.tap(index) },
    handle: (@Composable () -> Unit)? = null,
) {
    val song = rows.songs[index]
    val nowPlaying = LocalNowPlaying.current
    val isCurrent = nowPlaying?.mediaId == song.id
    val number = rows.picked.indexOf(song.id).takeIf { it >= 0 }?.plus(1)
    // Offline, songs that can't play now are dimmed.
    val dim = if (Offline.canPlay(song)) 1f else 0.38f
    SwipeToQueue(
        modifier.fillMaxWidth().height(64.dp).graphicsLayer { alpha = dim }, enabled = number == null,
        queue = { next -> rows.page.queueLinked(song, rows.playlist, next) },
        onClick = onClick, onHold = { rows.hold(index) },
    ) {
        // Thin colored bar marks songs that are linked into a group.
        GroupBar(rows.tags[song.id]?.color, joined && rows.joined(index, -1), joined && rows.joined(index, 1))
        Spacer(Modifier.width(12.dp))
        Box(contentAlignment = Alignment.Center) {
            if (trackNumber != null) {
                Box(Modifier.size(width = 32.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                    if (isCurrent) PlayingBars(nowPlaying?.playing == true, MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
                    else Text(if (trackNumber > 0) trackNumber.toString() else "", color = Secondary, fontSize = 15.sp)
                }
            } else {
                Artwork(song.id, 48.dp)
                if (isCurrent && number == null) OverCover(48.dp, 0.4f) { PlayingBars(nowPlaying?.playing == true, Color.White, Modifier.size(18.dp)) }
            }
            if (number != null) OverCover(48.dp) { PickNumber(number, 26.dp, 13) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Unspecified,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        SongMarks(song)
                    }
                    val sub = subtitle ?: if (song.album.isBlank()) song.artist else "${song.artist} · ${song.album}"
                    if (sub.isNotEmpty()) Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Secondary)
                }
                if (!rows.picking) {
                    MoreMenu { rows.page.songMenu(song, rows.playlist, rows.own(song), rows.onAlbumPage, playFromHere = { rows.play(index, here = true) }) }
                    handle?.invoke()
                }
                Spacer(Modifier.width(8.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** After a song's title: where it is, whether its tags miss something, and the favorite star. */
@Composable
private fun SongMarks(song: Song) {
    @Composable
    fun mark(icon: ImageVector, label: String, tint: Color, size: Dp = 14.dp) {
        Spacer(Modifier.width(4.dp))
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(size))
    }
    when (Downloads.states[song.id]) {
        Downloads.State.Done -> mark(Icons.Filled.DownloadDone, "Downloaded", Secondary)
        Downloads.State.Pending -> mark(Icons.Filled.Downloading, "Downloading", Secondary)
        else -> if (RemoteLibrary.isRemote(song.id)) mark(Icons.Outlined.Cloud, "Streaming", Secondary)
    }
    if (LocalFlagMissing.current && MissingInfo.hasImportantGaps(song)) {
        mark(Icons.Filled.ErrorOutline, "Missing info", LocalCover.current?.let { opaque(it.bar(MissingColor.rgb())) } ?: MissingColor)
    }
    if (song.id in LocalFavorites.current) mark(Icons.Filled.Star, "Favorite", MaterialTheme.colorScheme.primary, 13.dp)
}

/** Something on top of a row's cover, which it darkens to stay readable. */
@Composable
internal fun OverCover(size: Dp, dark: Float = 0.45f, content: @Composable () -> Unit) {
    Box(Modifier.size(size).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = dark)), contentAlignment = Alignment.Center) { content() }
}

/** The order a picked song was tapped in, on its cover. */
@Composable
internal fun PickNumber(n: Int, size: Dp, fontSize: Int) {
    Box(Modifier.size(size).clip(CircleShape).background(AccentFill), contentAlignment = Alignment.Center) {
        Text(n.toString(), color = Color.White, fontSize = fontSize.sp, fontWeight = FontWeight.Bold)
    }
}

/** A row that can be swiped right to queue its song, as on the iPhone: a short swipe is Play Next, a long one Add to Queue. */
@Composable
private fun SwipeToQueue(
    modifier: Modifier, enabled: Boolean, queue: (next: Boolean) -> Unit, onClick: () -> Unit, onHold: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var width by remember { mutableFloatStateOf(0f) }
    var drag by remember { mutableFloatStateOf(0f) }
    val nextAt = with(density) { 72.dp.toPx() }
    val queueAt = maxOf(width * 0.5f, with(density) { 170.dp.toPx() })
    /** What letting go now does: nothing (0), Play Next (1) or Add to Queue (2). */
    val zone = when { drag >= queueAt -> 2; drag >= nextAt -> 1; else -> 0 }
    LaunchedEffect(zone) { if (zone > 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val dragging = rememberDraggableState { delta -> drag = (drag + delta).coerceIn(0f, maxOf(width * 0.85f, nextAt)) }
    val swipe = if (!enabled) Modifier else Modifier.draggable(
        dragging, Orientation.Horizontal,
        onDragStopped = {
            if (drag >= nextAt) queue(drag < queueAt)
            animate(drag, 0f, animationSpec = spring(stiffness = 600f)) { v, _ -> drag = v }
        }
    )
    Box(modifier.onSizeChanged { width = it.width.toFloat() }) {
        if (drag > 0f) Row(
            Modifier.matchParentSize()
                .background(when (zone) { 2 -> Color(0xFFFF9500); 1 -> Color(0xFF5856D6); else -> Color.Gray.copy(alpha = 0.5f) })
                .padding(start = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (zone == 2) Icons.AutoMirrored.Filled.QueueMusic else Icons.AutoMirrored.Filled.PlaylistPlay,
                contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(if (zone == 2) "Add to Queue" else "Play Next", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Row(
            Modifier.fillMaxSize()
                .offset { IntOffset(drag.toInt(), 0) }
                .background(if (drag > 0f) MaterialTheme.colorScheme.background else Color.Transparent)
                .then(swipe)
                .combinedClickable(onClick = onClick, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onHold() }),
            verticalAlignment = Alignment.CenterVertically, content = content,
        )
    }
}

// ---------------- Dragging songs into another order ----------------

/** For [draggableSongs]: [onMove] puts a song where another one is. */
@Composable
internal fun rememberSongDrag(list: LazyListState, onMove: (song: Long, target: Long) -> Unit): ReorderableLazyListState {
    val tick = rememberTick()
    return rememberReorderableLazyListState(list, scrollThresholdPadding = barsWithTop()) { from, to ->
        val song = from.key as? Long
        val target = to.key as? Long
        if (song != null && target != null) {
            onMove(song, target)
            tick()
        }
    }
}

/**
 * The songs of a list you can reorder. Linked songs sitting together are one of the [blocks], so a
 * group is dragged as one piece (by one handle, on its first song) and passed whole by the others.
 */
internal fun LazyListScope.draggableSongs(rows: SongRows, blocks: List<IntRange>, drag: ReorderableLazyListState) {
    items(blocks, key = { rows.songs[it.first].id }) { block ->
        ReorderableItem(drag, key = rows.songs[block.first].id) { dragging ->
            val haptic = LocalHapticFeedback.current
            val lift by animateDpAsState(if (dragging) 10.dp else 0.dp, label = "lift")
            val scale by animateFloatAsState(if (dragging) 1.02f else 1f, label = "scale")
            Surface(
                shadowElevation = lift,
                // Clear, so the page's colors show, and solid while it's over other rows.
                color = if (lift > 0.dp) MaterialTheme.colorScheme.background else Color.Transparent,
                modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale },
            ) {
                Column {
                    for (index in block) SongRow(rows, index, handle = {
                        // The group's other songs keep the handle's place without the icon, so a touch
                        // there drags the group too instead of playing the song.
                        DragHandle(
                            if (block.count() > 1) "Drag to reorder the linked songs" else "Drag to reorder",
                            Secondary, visible = index == block.first,
                            onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                        )
                    })
                }
            }
        }
    }
}

/**
 * Letting go of a dragged song must never play one: taps on list rows are ignored while a drag is
 * on and for half a second after it ends ([blocks]).
 */
internal object DragGuard {
    @Volatile private var until = 0L
    fun started() { until = Long.MAX_VALUE }
    fun ended() { until = SystemClock.uptimeMillis() + 500 }
    fun blocks(): Boolean = SystemClock.uptimeMillis() < until
}

/**
 * A row's drag handle with a finger-sized target (44 dp wide, the row's full height), so a touch
 * that just misses the icon drags instead of playing the song. [visible] false: the same target
 * without the icon.
 */
@Composable
internal fun ReorderableCollectionItemScope.DragHandle(description: String, tint: Color, visible: Boolean = true, onDragStarted: () -> Unit = {}) {
    Box(
        Modifier.width(44.dp).fillMaxHeight().draggableHandle(
            onDragStarted = { DragGuard.started(); onDragStarted() },
            onDragStopped = { DragGuard.ended() },
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (visible) Icon(Icons.Filled.DragHandle, contentDescription = description, tint = tint)
    }
}

// ---------------- Picking songs ----------------

/** The bar while songs are picked: Cancel, how many, and what to do with them ([own]: the page's own items). */
@Composable
internal fun PickedBar(rows: SongRows, own: () -> List<MenuItem> = { emptyList() }) {
    Row(Modifier.fillMaxWidth().height(TOP_BAR).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { rows.picked.clear() }, modifier = Modifier.height(44.dp).glass(CircleShape)) {
            Text("Cancel", color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp)
        }
        Text(
            "${rows.picked.size} selected", Modifier.weight(1f), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold, fontSize = 16.sp
        )
        Row(Modifier.height(44.dp).glass(CircleShape), verticalAlignment = Alignment.CenterVertically) { MoreMenu { rows.pickedMenu(own()) } }
    }
}

// ---------------- Linked songs' colors ----------------

/** Colors for the side bar on linked songs; each group gets one. */
internal val GroupColors = listOf(
    Color(0xFFFF9F0A), // orange
    Color(0xFF30B0C7), // teal
    Color(0xFFAF52DE), // purple
    Color(0xFF34C759), // green
    Color(0xFF0A84FF), // blue
    Color(0xFFFFD60A), // yellow
)

/** Which group a song belongs to, and that group's color. */
data class GroupTag(val groupId: String, val color: Color)

/**
 * The colored bar on the left of a linked song. When the songs above/below are in the same
 * group, the bar runs to the row edge so neighbouring bars join into one continuous line.
 */
@Composable
internal fun GroupBar(color: Color?, joinTop: Boolean, joinBottom: Boolean, inset: Dp = 10.dp) {
    // On a page in its cover's colors, a bar in one of those same colors still has to stand out.
    val cover = LocalCover.current
    val shown = remember(color, cover) { if (color == null || cover == null) color else opaque(cover.bar(color.rgb())) }
    Box(
        Modifier.width(4.dp).fillMaxHeight()
            .padding(top = if (joinTop) 0.dp else inset, bottom = if (joinBottom) 0.dp else inset)
            .clip(RoundedCornerShape(topEnd = if (joinTop) 0.dp else 2.dp, bottomEnd = if (joinBottom) 0.dp else 2.dp))
            .background(shown ?: Color.Transparent)
    )
}

/**
 * A group's bar color: its custom color, else from its album art, else one of [GroupColors]. [index]
 * is its place among the library-wide groups, a playlist's own coming after those.
 */
internal fun AppViewModel.groupColor(index: Int, group: LinkGroup): Color =
    group.color?.let { Color(it) }
        ?: (if (settings.artColors) groupArt.colors[group.id]?.let { Color(it) } else null)
        ?: GroupColors[index % GroupColors.size]

/** Song id -> its group's tag. In a [playlist], the playlist's own links win over library-wide ones. */
internal fun groupTagsFor(vm: AppViewModel, playlist: Playlist?): Map<Long, GroupTag> = buildMap {
    (vm.lists.groups + playlist?.groups.orEmpty()).forEachIndexed { i, g ->
        val tag = GroupTag(g.id, vm.groupColor(i, g))
        g.songIds.forEach { put(it, tag) }
    }
}

/** Marks songs and fields with missing info. */
internal val MissingColor = Color(0xFFFF9F0A)
