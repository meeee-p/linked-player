package com.linkedplayer.app.ui.playing

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.GlassSecondary
import com.linkedplayer.app.ui.parts.glass
import com.linkedplayer.app.ui.parts.pressScale
import com.linkedplayer.app.ui.parts.rememberTick
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What's playing right now, for the mini player, Now Playing and the marks on song rows. It lives
 * as long as the app is open, so it still knows while the player reconnects (after turning the
 * phone, or coming back to the app).
 */
@Stable
internal class PlayerUi {
    /** Null when nothing is queued, or the player hasn't said yet. */
    var title by mutableStateOf<String?>(null)
        private set
    var artist by mutableStateOf("")
        private set
    var album by mutableStateOf("")
        private set
    var mediaId by mutableStateOf<Long?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var index by mutableIntStateOf(0)
        private set
    var count by mutableIntStateOf(0)
        private set
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
        private set
    /** Goes up whenever the queue changed, also when only its order did (while paused, nothing else here moves then). */
    var queueChanges by mutableIntStateOf(0)
        private set
    /** The player said there's nothing to play. */
    var nothingQueued by mutableStateOf(false)
        private set

    fun update(controller: MediaController, queueChanged: Boolean = true) {
        if (queueChanged) queueChanges++
        val md = controller.mediaMetadata
        count = controller.mediaItemCount
        nothingQueued = count == 0
        title = if (count > 0) md.title?.toString().orEmpty() else null
        artist = md.artist?.toString().orEmpty()
        album = md.albumTitle?.toString().orEmpty()
        mediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
        playing = controller.isPlaying
        // Fall back to the song's known length when the stream doesn't report one.
        val length = controller.duration
        val known = controller.currentMediaItem?.mediaMetadata?.durationMs ?: 0L
        durationMs = if (length == C.TIME_UNSET || length <= 0) known.coerceAtLeast(0L) else length
        index = controller.currentMediaItemIndex
        repeatMode = controller.repeatMode
    }
}

/** Keeps [ui] up to date from the player while the app is open. */
@Composable
internal fun FollowPlayer(ui: PlayerUi, controller: MediaController?) = DisposableEffect(controller) {
    if (controller == null) return@DisposableEffect onDispose { }
    ui.update(controller)
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = ui.update(controller, events.contains(Player.EVENT_TIMELINE_CHANGED))
    }
    controller.addListener(listener)
    onDispose { controller.removeListener(listener) }
}

@Composable
internal fun MiniPlayer(ui: PlayerUi, controller: MediaController?, onOpen: () -> Unit) {
    val title = ui.title ?: return
    val tick = rememberTick()
    val interaction = remember { MutableInteractionSource() }

    // Thin progress line along the bottom of the bar.
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(controller, ui.playing, ui.mediaId, ui.durationMs) {
        while (true) {
            val d = ui.durationMs
            progress = if (controller != null && d > 0) (controller.currentPosition.toFloat() / d).coerceIn(0f, 1f) else 0f
            if (!ui.playing) break
            delay(500)
        }
    }

    // Swipe up on the bar to open Now Playing; it follows the finger and springs back if not far enough.
    val scope = rememberCoroutineScope()
    val lift = remember { Animatable(0f) }
    Box(
        // Taller with a large font size, so its two lines always fit.
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .graphicsLayer { translationY = lift.value }
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        if (total < -60f) {
                            tick()
                            onOpen()
                        }
                        scope.launch { lift.animateTo(0f, spring(dampingRatio = 0.7f)) }
                    },
                    onDragCancel = { scope.launch { lift.animateTo(0f, spring(dampingRatio = 0.7f)) } },
                ) { _, amount ->
                    total += amount
                    scope.launch { lift.snapTo((total * 0.5f).coerceIn(-40f, 0f)) }
                }
            }
            .pressScale(interaction, 0.98f)
            .glass(CircleShape)
            .clickable(interactionSource = interaction, indication = ripple(), onClick = onOpen),
    ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(ui.mediaId, 40.dp, corner = 20.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(ui.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = GlassSecondary)
                }
                IconButton(onClick = {
                    tick()
                    controller?.let { if (it.isPlaying) it.pause() else it.play() }
                }) {
                    PlayPauseIcon(ui.playing, MaterialTheme.colorScheme.onSurface, 30.dp)
                }
                IconButton(onClick = {
                    tick()
                    controller?.seekToNext()
                }) {
                    Icon(Icons.Filled.FastForward, contentDescription = "Next", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(28.dp))
                }
            }
            // Clear of the capsule's round ends.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 28.dp).height(2.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
            ) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
    }
}

/** Play/pause icon that pops when it switches. */
@Composable
internal fun PlayPauseIcon(playing: Boolean, tint: Color, size: Dp) {
    AnimatedContent(
        targetState = playing,
        transitionSpec = {
            (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut())
        },
        label = "playPause"
    ) { isPlaying ->
        Icon(
            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = tint, modifier = Modifier.size(size)
        )
    }
}

