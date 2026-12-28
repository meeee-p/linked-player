package com.linkedplayer.app.ui.parts

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.formatTime
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LinkGroup
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.playing.PlayerDim
import com.linkedplayer.app.ui.playing.PlayerUi
import com.linkedplayer.app.ui.playing.SongClock
import com.linkedplayer.shared.GroupProgress
import com.linkedplayer.shared.LinkedNames

/**
 * A linked song's group under the volume: one box per song, the playing one lit in the group's
 * color; tap another to play it. Only the group's songs queued together around the playing one, in
 * the group's order ([GroupProgress.queueRun]), so the boxes and the bar under them show the same
 * songs. Hidden when there aren't two. Same as the Windows app.
 */
@Composable
internal fun GroupStrip(ui: PlayerUi, vm: AppViewModel, clock: SongClock) {
    val id = ui.mediaId ?: return
    val playlist = vm.lists.queuePlaylist
    val found = remember(id, vm.lists.groups, playlist, vm.groupArt.colors, vm.settings.artColors) {
        val canonical = Dedup.canonical(id)
        // The queue's playlist's own links count first.
        fun find(groups: List<LinkGroup>, before: Int) =
            groups.indexOfFirst { id in it.songIds || canonical in it.songIds }.takeIf { it >= 0 }?.let { groups[it] to vm.groupColor(before + it, groups[it]) }
        find(playlist?.groups.orEmpty(), vm.lists.groups.size) ?: find(vm.lists.groups, 0)
    } ?: return
    val (group, color) = found
    // The player's queue isn't Compose state: looked at again as the song plays and when the queue changes.
    val run = remember(group, clock.controller) {
        derivedStateOf { clock.position; ui.index; ui.count; ui.mediaId; clock.controller?.let { queuedRun(it, group) } }
    }.value ?: return
    // The playing song's box, deep enough for its white title whatever the group's color.
    val lit = remember(color) { opaque(GlassColors.legible(color.rgb(), GlassColors.WHITE)) }
    Spacer(Modifier.height(10.dp))
    Column(Modifier.fillMaxWidth().clearGlass(RoundedCornerShape(20.dp), dark = true).padding(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        run.songs.forEachIndexed { i, songId ->
            val playing = i == run.at
            val title = vm.songById(songId)?.title ?: "Missing song"
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (playing) lit else Color.White.copy(alpha = 0.09f))
                    .clickable(enabled = !playing) { clock.playAt(run.first + i) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    title, color = if (playing) Color.White else Color.White.copy(alpha = 0.85f), fontSize = 12.sp,
                    fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Column(Modifier.padding(horizontal = 6.dp)) { GroupProgressBar(group, run, color, ui, vm, clock) }
    }
}

/** A linked group's [songs] as they're queued together: the first at [first] in the queue, the playing one at [at] among them. */
private data class QueuedRun(val first: Int, val at: Int, val songs: List<Long>)

private fun queuedRun(c: MediaController, group: LinkGroup): QueuedRun? {
    val ids = group.songIds
    val here = c.currentMediaItemIndex
    val lo = maxOf(0, here - ids.size)
    val hi = minOf(c.mediaItemCount - 1, here + ids.size)
    if (here !in lo..hi) return null
    val window = (lo..hi).map { i ->
        c.getMediaItemAt(i).mediaId.toLongOrNull()?.let { m -> if (m in ids) m else Dedup.canonical(m) } ?: Long.MIN_VALUE
    }
    val run = GroupProgress.queueRun(window, here - lo, ids) ?: return null
    return QueuedRun(lo + run.first, here - lo - run.first, window.slice(run))
}

/**
 * The linked group's progress, under its songs: one piece per song (as long as the song), filled as
 * the group plays, with the group's name and its time played and left. The queue keeps played
 * songs, so going back doesn't change it. Drag it (or tap it) to move through those songs.
 */
@Composable
private fun GroupProgressBar(
    group: LinkGroup, run: QueuedRun, color: Color, ui: PlayerUi, vm: AppViewModel, clock: SongClock,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val c = clock.controller ?: return
    val at = run.at
    val lengths = run.songs.mapIndexed { k, id -> if (k == at && ui.durationMs > 0) ui.durationMs else (vm.songById(id)?.durationMs ?: 0L) }
    val name = LinkedNames.shown(group.name, group.songIds.mapNotNull { vm.songById(it)?.title })
    val total = GroupProgress.totalMs(lengths)
    val fraction = dragging?.toDouble() ?: GroupProgress.fraction(lengths, at, clock.position)
    val thickness by animateDpAsState(if (dragging != null) 9.dp else 5.dp, label = "groupBar")
    fun go(f: Float) {
        val spot = GroupProgress.spotAt(lengths, f.toDouble())
        if (spot.index == at) clock.seekTo(spot.positionMs) else c.seekTo(run.first + spot.index, spot.positionMs)
    }
    Spacer(Modifier.height(6.dp))
    Box(
        Modifier.fillMaxWidth().height(22.dp)
            .pointerInput(lengths, at) {
                detectTapGestures(onTap = { o -> go((o.x / size.width).coerceIn(0f, 1f)) })
            }
            .pointerInput(lengths, at) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { go(it) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { c, _ ->
                    c.consume()
                    dragging = (c.position.x / size.width).coerceIn(0f, 1f)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxWidth().height(thickness)) {
            val gap = 3.dp.toPx()
            val usable = (size.width - gap * (lengths.size - 1).coerceAtLeast(0)).coerceAtLeast(1f)
            val filled = (fraction * size.width).toFloat()
            val r = CornerRadius(size.height / 2, size.height / 2)
            var x = 0f
            for (len in lengths) {
                val w = (if (total > 0) usable * len.coerceAtLeast(0) / total.toFloat() else usable / lengths.size).coerceAtLeast(2f)
                drawRoundRect(Color.White.copy(alpha = 0.2f), Offset(x, 0f), Size(w, size.height), r)
                val fw = (filled - x).coerceIn(0f, w)
                if (fw > 0f) {
                    clipRect(left = x, top = 0f, right = x + fw, bottom = size.height) {
                        drawRoundRect(color.copy(alpha = if (dragging != null) 1f else 0.9f), Offset(x, 0f), Size(w, size.height), r)
                    }
                }
                x += w + gap
            }
        }
    }
    val playedMs = (fraction * total).toLong()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(playedMs), color = PlayerDim, fontSize = 11.sp)
        Text(name, color = PlayerDim, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("-" + formatTime((total - playedMs).coerceAtLeast(0)), color = PlayerDim, fontSize = 11.sp)
    }
}
