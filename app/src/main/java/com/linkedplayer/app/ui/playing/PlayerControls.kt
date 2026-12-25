package com.linkedplayer.app.ui.playing

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.formatTime
import com.linkedplayer.app.library.AudioInfo
import com.linkedplayer.app.library.AudioInfoReader
import com.linkedplayer.app.library.BetterCopy
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.SongSource
import com.linkedplayer.app.library.source
import com.linkedplayer.app.player.Cast
import com.linkedplayer.app.player.FineVolume
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.parts.QualityBadge
import com.linkedplayer.app.ui.parts.QualityDialog
import com.linkedplayer.app.ui.parts.SourceBadge
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.clearGlass
import com.linkedplayer.app.ui.parts.rememberTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The quieter text on Now Playing. */
internal val PlayerDim = Color.White.copy(alpha = 0.6f)

/** How far the playing song is, read twice a second while Now Playing is open. */
@Stable
internal class SongClock {
    var controller by mutableStateOf<MediaController?>(null)
        private set
    var position by mutableLongStateOf(0L)
        private set
    /** Up to where the player has a streamed song. */
    var loadedTo by mutableLongStateOf(0L)
        private set

    fun follow(player: MediaController?) {
        controller = player
        read()
    }

    fun read() {
        val c = controller ?: return // reconnecting: keep what was there
        position = c.currentPosition
        loadedTo = c.bufferedPosition
    }

    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        read()
    }

    /** Plays [songId], one of the [within] songs before or after the playing one in the queue. False when it isn't there. */
    fun playNear(songId: Long, within: Int): Boolean {
        val c = controller ?: return true
        val here = c.currentMediaItemIndex
        val near = (maxOf(0, here - within)..minOf(c.mediaItemCount - 1, here + within))
            .firstOrNull { i -> c.getMediaItemAt(i).mediaId.toLongOrNull()?.let { it == songId || Dedup.canonical(it) == songId } == true } ?: return false
        c.seekTo(near, 0)
        return true
    }
}

@Composable
internal fun rememberSongClock(ui: PlayerUi, controller: MediaController?): SongClock {
    val clock = remember { SongClock() }
    LaunchedEffect(controller, ui.mediaId) {
        clock.follow(controller)
        while (true) { delay(500); clock.read() }
    }
    return clock
}

/** The song's bar, with the badges (quality, plays, where it comes from) between its times. */
@Composable
internal fun SongProgress(ui: PlayerUi, vm: AppViewModel, clock: SongClock) {
    val ctx = LocalContext.current
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    val song = ui.mediaId?.let(vm::songById)
    // The server's lossless copy playing instead of the phone's compressed one (BetterCopy)?
    val betterId = remember(ui.mediaId, song) { song?.let { BetterCopy.streamIdFor(ctx, it.id) } }
    val source = if (betterId != null) SongSource.Streaming else song?.source()
    val streaming = source == SongSource.Streaming && Cast.active == null
    // Unknown length (rare now): keep the bar empty instead of showing it full.
    val lengthKnown = ui.durationMs > 0
    val duration = ui.durationMs.coerceAtLeast(1L)
    fun part(ms: Long) = if (lengthKnown) (ms.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val fraction = scrubbing ?: part(clock.position)
    FlatSlider(
        value = fraction,
        buffered = if (streaming) part(clock.loadedTo) else 0f,
        onChange = { scrubbing = it },
        onFinished = {
            scrubbing?.let { if (lengthKnown) clock.seekTo((it * duration).toLong()) }
            scrubbing = null
        },
    )
    val shownMs = (fraction * duration).toLong()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val times = Modifier.widthIn(min = 44.dp)
        Text(formatTime(if (lengthKnown) shownMs else clock.position), times, color = PlayerDim, fontSize = 12.sp)
        Row(
            Modifier.weight(1f).height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (song != null) {
                FileBadge(song, Modifier.weight(1f, fill = false))
                PlaysBadge(vm.playCount(song))
                if (source != null && vm.hasStreaming) {
                    val saved = if (streaming) rememberSavedPart(betterId ?: song.id) ?: 0f else null
                    SourceBadge(source, saved, Modifier.fillMaxHeight()) {
                        vm.showSnack(
                            when {
                                betterId != null -> "Streaming the server's lossless copy (this phone's copy is compressed)"
                                source == SongSource.Downloaded -> "Downloaded · kept on this phone"
                                saved == null -> source.label
                                saved >= 1f -> "Streaming · fully loaded (a temporary copy, not a download)"
                                else -> "Streaming · ${(saved * 100).toInt()}% loaded so far"
                            }
                        )
                    }
                }
            }
        }
        Text(
            if (lengthKnown) "-" + formatTime(ui.durationMs - shownMs) else "--:--", times,
            color = PlayerDim, fontSize = 12.sp, textAlign = TextAlign.End
        )
    }
}

/** How much of a streamed song is saved on the phone, 0 to 1; null while unknown. */
@Composable
private fun rememberSavedPart(id: Long): Float? {
    val ctx = LocalContext.current
    val saved by produceState<Float?>(null, id) {
        value = null
        while (value.let { it == null || it < 1f }) {
            value = withContext(Dispatchers.IO) { StreamCache.cachedFraction(ctx, id) }
            delay(1000)
        }
    }
    return saved
}

/** The playing file's format and quality; opens its details. */
@Composable
private fun FileBadge(song: Song, modifier: Modifier) {
    val ctx = LocalContext.current
    var details by remember { mutableStateOf(false) }
    val info by produceState<AudioInfo?>(null, song.id) {
        value = null
        value = withContext(Dispatchers.IO) { AudioInfoReader.read(ctx, song) }
    }
    info?.let {
        QualityBadge(it, modifier) { details = true }
        if (details) QualityDialog(it) { details = false }
    }
}

/** How many times you've played it (the usual play rule). */
@Composable
private fun PlaysBadge(plays: Int) = Row(
    Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 8.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(Icons.Filled.Headphones, contentDescription = null, tint = PlayerDim, modifier = Modifier.size(12.dp))
    Spacer(Modifier.width(4.dp))
    Text(
        when (plays) { 0 -> "1st play"; 1 -> "Played once"; else -> "Played $plays times" },
        color = PlayerDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
    )
}

/** Previous, play/pause and next, all three the same size (the owner's choice on every app). */
@Composable
internal fun Transport(ui: PlayerUi, controller: MediaController?) {
    val tick = rememberTick()
    @Composable
    fun Key(action: (MediaController) -> Unit, icon: @Composable () -> Unit) =
        IconButton(onClick = { tick(); controller?.let(action) }, modifier = Modifier.size(64.dp), content = icon)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Key({ it.seekToPrevious() }) { Icon(Icons.Filled.FastRewind, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(44.dp)) }
        Key({ if (it.isPlaying) it.pause() else it.play() }) { PlayPauseIcon(ui.playing, Color.White, 48.dp) }
        Key({ it.seekToNext() }) { Icon(Icons.Filled.FastForward, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(44.dp)) }
    }
}

/** The volume bar: the phone's, or the DLNA device's while casting. */
@Composable
internal fun VolumeBar() {
    @Composable
    fun Speaker(icon: ImageVector) = Icon(icon, contentDescription = null, tint = PlayerDim.copy(alpha = 0.45f), modifier = Modifier.size(18.dp))
    val phone = rememberPhoneVolume()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Speaker(Icons.AutoMirrored.Filled.VolumeDown)
        val casting = Cast.active != null
        FlatSlider(
            value = if (casting) Cast.volume.coerceAtLeast(0) / 100f else phone.level,
            onChange = { if (casting) Cast.setVolume((it * 100).toInt()) else phone.change(it) },
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            subtle = true,
        )
        Speaker(Icons.AutoMirrored.Filled.VolumeUp)
    }
}

/** The phone's music volume, made smooth: its own step plus a fine trim inside the app (see [FineVolume]). */
@Stable
private class PhoneVolume(private val audio: AudioManager) {
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    private var step = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    /** 0 to 1. */
    var level by mutableFloatStateOf(FineVolume.level(step, max))
        private set

    fun change(to: Float) {
        level = to
        val (newStep, trim) = FineVolume.split(to, max)
        if (newStep != step) {
            step = newStep
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, newStep, 0)
        }
        FineVolume.set(trim)
    }

    /** Changed with the volume buttons? Then follow the phone's step and drop the trim. */
    fun read() {
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (now == step) return
        step = now
        FineVolume.set(1f)
        level = now.toFloat() / max
    }
}

@Composable
private fun rememberPhoneVolume(): PhoneVolume {
    val ctx = LocalContext.current
    val volume = remember { PhoneVolume(ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager) }
    LaunchedEffect(volume) { while (true) { volume.read(); delay(500) } }
    return volume
}

/** A thin, handle-free bar like Apple Music's; it thickens while you drag. Tap or drag anywhere on it. */
@Composable
private fun FlatSlider(
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** How far ahead a streamed song is loaded (0–1), drawn lighter behind the played part. */
    buffered: Float = 0f,
    onFinished: () -> Unit = {},
    /** Thinner and dimmer (the volume bar, kept low-key like Apple Music's). */
    subtle: Boolean = false,
) {
    var active by remember { mutableStateOf(false) }
    val change by rememberUpdatedState(onChange)
    val finished by rememberUpdatedState(onFinished)
    val thickness by animateDpAsState(if (active) 10.dp else if (subtle) 4.dp else 6.dp, label = "barThickness")
    Box(
        modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { active = true; tryAwaitRelease(); active = false },
                    onTap = { o -> change((o.x / size.width).coerceIn(0f, 1f)); finished() }
                )
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> active = true; change((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { active = false; finished() },
                    onDragCancel = { active = false; finished() },
                ) { c, _ ->
                    c.consume()
                    change((c.position.x / size.width).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier.fillMaxWidth().height(thickness).clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.22f))
        ) {
            val loaded by animateFloatAsState(buffered.coerceIn(0f, 1f), tween(400), label = "loaded")
            if (loaded > 0f) {
                Box(Modifier.fillMaxWidth(loaded).fillMaxHeight().background(Color.White.copy(alpha = 0.22f)))
            }
            Box(
                Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight()
                    .background(Color.White.copy(alpha = if (active) 1f else if (subtle) 0.55f else 0.8f))
            )
        }
    }
}

/** A round button that gets a soft highlight while its mode is on. */
@Composable
internal fun ToggleChip(on: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(48.dp).clearGlass(CircleShape, dark = true)
            .background(if (on) Color.White.copy(alpha = 0.18f) else Color.Transparent)
            .bouncyClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content() }
}
