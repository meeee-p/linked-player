package com.linkedplayer.app.ui.playing

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.media3.session.MediaController
import com.linkedplayer.app.common.formatTime
import com.linkedplayer.app.library.ArtColors
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.player.ABLoop
import com.linkedplayer.app.player.Cast
import com.linkedplayer.app.player.EqSettings
import com.linkedplayer.app.player.SleepTimer
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.state.startRadio
import com.linkedplayer.app.ui.parts.AccentColor
import com.linkedplayer.app.ui.parts.ArtCache
import com.linkedplayer.app.ui.parts.Artwork
import com.linkedplayer.app.ui.parts.ColorWash
import com.linkedplayer.app.ui.parts.GroupStrip
import com.linkedplayer.app.ui.parts.bouncyClickable
import com.linkedplayer.app.ui.parts.clearGlass
import com.linkedplayer.app.ui.parts.rememberNowPlayingWash
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.app.ui.settings.EqualizerDialog
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PlainBackground = Color(0xFF2C2C2E)

/**
 * Now Playing, over the whole app: the cover with the song under it, or Up Next with the song on
 * top, then the controls. Swipe down to close it (or to leave Up Next), up to open Up Next.
 */
@Composable
internal fun NowPlayingScreen(ui: PlayerUi, controller: MediaController?, vm: AppViewModel, onOpenLibrary: (String) -> Unit, onClose: () -> Unit) {
    val tick = rememberTick()
    val scope = rememberCoroutineScope()
    val clock = rememberSongClock(ui, controller)
    val drag = remember { SheetDrag(scope) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var showCast by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)
    WhiteStatusBar()
    if (showCast) CastDialog { showCast = false }

    Box(Modifier.fillMaxSize().offset { IntOffset(0, drag.screen.roundToInt()) }.background(coverColor(ui.mediaId))) {
        // The blurred cover (its colors) behind everything; the plain color until it's ready, or without one.
        ColorWash(rememberNowPlayingWash(ui.mediaId), Modifier.matchParentSize())
        Column(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { drag.start() },
                        onDragEnd = {
                            when (drag.letGo(showQueue)) {
                                SheetDrag.Went.Down -> { tick(); if (showQueue) { showQueue = false; drag.settle() } else onClose() } // slides away from where the finger left it
                                SheetDrag.Went.Up -> { tick(); showQueue = true; drag.settle() }
                                SheetDrag.Went.Nowhere -> drag.settle()
                            }
                        },
                        onDragCancel = { drag.settle() },
                    ) { _, amount -> drag.by(amount, showQueue) }
                }
                .statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp)
        ) {
            Grabber { if (showQueue) showQueue = false else onClose() }
            if (!showQueue) vm.lists.queuePlaylist?.let { PlayerLine("Playing from ${it.name}", Modifier.padding(bottom = 4.dp), PlayerDim) }
            CoverOrQueue(ui, showQueue, Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                translationY = drag.content
                alpha = 1f - (abs(drag.content) / 900f).coerceIn(0f, 0.5f)
            }) {
                // The playing song at the very top; the queue below it.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                    Box(Modifier.shadow(8.dp, RoundedCornerShape(8.dp)).clickable { showQueue = false }) { Artwork(ui.mediaId, 64.dp, corner = 8.dp) }
                    Spacer(Modifier.width(14.dp))
                    SongTitle(ui, vm, clock, compact = true, onOpenLibrary, Modifier.weight(1f))
                }
                UpNext(ui, controller, vm)
            }
            if (!showQueue) SongTitle(ui, vm, clock, compact = false, onOpenLibrary, Modifier.padding(top = 24.dp))
            Spacer(Modifier.height(16.dp))
            SongProgress(ui, vm, clock)
            Spacer(Modifier.height(12.dp))
            Transport(ui, controller)
            Spacer(Modifier.height(8.dp))
            VolumeBar()
            GroupStrip(ui, vm, clock)
            LoopLine(ui)
            CastLines { showCast = true }
            // Play on another device in the middle (like AirPlay); queue button bottom right
            // (Up Next also opens by swiping up).
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Box(Modifier.align(Alignment.Center)) { CastButton(tint = PlayerDim) { showCast = true } }
                Box(Modifier.align(Alignment.CenterEnd)) {
                    ToggleChip(on = showQueue, onClick = { showQueue = !showQueue }) {
                        Icon(
                            Icons.AutoMirrored.Filled.QueueMusic, contentDescription = if (showQueue) "Hide up next" else "Show up next",
                            tint = if (showQueue) Color.White else PlayerDim
                        )
                    }
                }
            }
            if (SleepTimer.active) SleepLine()
        }
    }
}

/** Moves Now Playing with the finger, and back into place when a swipe doesn't go far enough. */
@Stable
private class SheetDrag(private val scope: CoroutineScope) {
    enum class Went { Down, Up, Nowhere }

    private val screenY = Animatable(0f)
    private val contentY = Animatable(0f)
    private var total = 0f
    /** How far down the whole screen is, on its way to closing. */
    val screen: Float get() = screenY.value
    /** How far the cover (or Up Next) follows a swipe that switches between them. */
    val content: Float get() = contentY.value

    fun start() { total = 0f }

    fun by(amount: Float, queueOpen: Boolean) {
        total += amount
        scope.launch {
            when {
                queueOpen -> contentY.snapTo((total * 0.35f).coerceAtLeast(0f))
                total >= 0f -> { screenY.snapTo(total); contentY.snapTo(0f) }
                else -> contentY.snapTo(total * 0.35f)
            }
        }
    }

    fun letGo(queueOpen: Boolean): Went = when {
        total > 250f -> Went.Down
        total < -150f && !queueOpen -> Went.Up
        else -> Went.Nowhere
    }

    fun settle() {
        val back = spring<Float>(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)
        scope.launch { screenY.animateTo(0f, back) }
        scope.launch { contentY.animateTo(0f, back) }
    }
}

/** Light status bar icons over the dark background while this is open. */
@Composable
private fun WhiteStatusBar() {
    val activity = LocalContext.current as? Activity ?: return
    val lightPages = MaterialTheme.colorScheme.background != Color.Black
    DisposableEffect(Unit) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        fun dark(icons: Boolean) { bars.isAppearanceLightStatusBars = icons; bars.isAppearanceLightNavigationBars = icons }
        dark(icons = false)
        onDispose { dark(icons = lightPages) }
    }
}

/** A background color from the song's cover, fading from one song's to the next. */
@Composable
private fun coverColor(songId: Long?): Color {
    val ctx = LocalContext.current
    val target by produceState(PlainBackground, songId, ArtCache.version) {
        if (songId != null) value = withContext(Dispatchers.IO) { ArtColors.backgroundFor(ctx, songId) }?.let { Color(it) } ?: PlainBackground
    }
    return animateColorAsState(target, tween(600), label = "background").value
}

@Composable
private fun Grabber(onClick: () -> Unit) = Box(Modifier.fillMaxWidth().height(32.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
    Box(Modifier.size(width = 40.dp, height = 5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.4f)))
}

/** The big cover, or Up Next ([queue]); they slide into each other. */
@Composable
private fun CoverOrQueue(ui: PlayerUi, showQueue: Boolean, modifier: Modifier, queue: @Composable ColumnScope.() -> Unit) = AnimatedContent(
    targetState = showQueue,
    transitionSpec = {
        if (targetState) {
            (slideInVertically(tween(320)) { it / 3 } + fadeIn(tween(320))) togetherWith
                (slideOutVertically(tween(260)) { -it / 6 } + fadeOut(tween(200)) + scaleOut(tween(260), targetScale = 0.92f))
        } else {
            (slideInVertically(tween(320)) { -it / 6 } + fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.92f)) togetherWith
                (slideOutVertically(tween(260)) { it / 3 } + fadeOut(tween(200)))
        }
    },
    label = "queueOrArt", modifier = modifier, contentAlignment = Alignment.Center,
) { open ->
    if (open) Column(Modifier.fillMaxSize(), content = queue)
    else BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Shrinks a little when paused, like Apple Music.
        val scale by animateFloatAsState(if (ui.playing) 1f else 0.82f, spring(dampingRatio = 0.6f), label = "artScale")
        val side = minOf(maxWidth, maxHeight)
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.shadow(if (ui.playing) 28.dp else 10.dp, RoundedCornerShape(12.dp))) {
            Artwork(ui.mediaId, side, corner = 12.dp)
        }
    }
}

/**
 * Title, artist, star and ⋯: under the cover, or ([compact]) beside the small cover in Up Next. Tap
 * the title for its album and the artist for their page, when they're in the library.
 */
@Composable
private fun SongTitle(ui: PlayerUi, vm: AppViewModel, clock: SongClock, compact: Boolean, openInLibrary: (String) -> Unit, modifier: Modifier) {
    val song = ui.mediaId?.let(vm::songById)
    val album = remember(song, vm.albums) { song?.let { vm.albumIdFor(it.id) } }
    val artist = remember(song, vm.artists) { song?.let { vm.findArtist(it.artist) ?: vm.findArtist(it.albumArtist) } }
    @Composable
    fun Line(text: String, size: TextUnit, color: Color, weight: FontWeight?, route: String?) = Text(
        text, if (route != null) Modifier.bouncyClickable { openInLibrary(route) } else Modifier,
        color = color, fontSize = size, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Line(ui.title.orEmpty(), if (compact) 17.sp else 22.sp, Color.White, FontWeight.SemiBold, album?.let { "album/$it" })
            Line(ui.artist, if (compact) 15.sp else 20.sp, PlayerDim, null, artist?.let { "artist/${it.name}" })
        }
        Spacer(Modifier.width(8.dp))
        if (song != null) {
            Star(song.id in vm.lists.favoriteIds) { vm.lists.toggleFavorite(song) }
            Spacer(Modifier.width(8.dp))
        }
        PlayerMenu(ui, song, vm, clock)
    }
}

@Composable
private fun RoundGlass(onClick: () -> Unit, content: @Composable () -> Unit) =
    IconButton(modifier = Modifier.size(44.dp).clearGlass(CircleShape, dark = true), onClick = onClick, content = content)

@Composable
private fun Star(on: Boolean, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    RoundGlass({ haptic.performHapticFeedback(HapticFeedbackType.LongPress); onClick() }) {
        AnimatedContent(
            targetState = on,
            transitionSpec = {
                (scaleIn(initialScale = 0.3f, animationSpec = spring(dampingRatio = 0.4f)) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut())
            },
            label = "favorite"
        ) { favorite ->
            Icon(
                if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (favorite) "Remove from Favorite Songs" else "Add to Favorite Songs",
                tint = Color.White, modifier = Modifier.size(25.dp)
            )
        }
    }
}

/** The ⋯ of Now Playing: radio, equalizer, sleep timer and A–B loop. A dot says one of them is on. */
@Composable
private fun PlayerMenu(ui: PlayerUi, song: Song?, vm: AppViewModel, clock: SongClock) {
    val tick = rememberTick()
    var open by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    var equalizer by remember { mutableStateOf(false) }
    if (equalizer) EqualizerDialog { equalizer = false }
    val loop = ABLoop.isSet(ui.mediaId?.toString())

    @Composable
    fun Item(text: String, icon: ImageVector, on: Boolean = false, trailing: @Composable (() -> Unit)? = null, action: () -> Unit) = DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (on) AccentColor else LocalContentColor.current) },
        trailingIcon = trailing,
        onClick = { open = false; action() },
    )
    Box {
        RoundGlass({ open = true }) {
            Box {
                Icon(Icons.Filled.MoreHoriz, contentDescription = "More", tint = Color.White, modifier = Modifier.size(25.dp))
                if (EqSettings.enabled || SleepTimer.active || loop) Box(Modifier.size(7.dp).align(Alignment.TopEnd).clip(CircleShape).background(AccentColor))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // Radio from the playing song (songs like it, linked groups kept whole).
            if (song != null) Item("Start radio", Icons.Filled.Radio) { vm.startRadio(clock.controller, song) }
            Item("Equalizer", Icons.Filled.GraphicEq, EqSettings.enabled, { Text(if (EqSettings.enabled) "On" else "Off", fontSize = 13.sp) }) { equalizer = true }
            Item("Sleep timer", Icons.Filled.Bedtime, SleepTimer.active, { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }) { sleep = true }
            Item(if (!loop) "Loop from here (A–B)" else if (!ABLoop.active) "End loop here" else "Turn off loop", Icons.Filled.Loop, loop) {
                tick()
                clock.read()
                vm.showSnack(ABLoop.tap(ui.mediaId?.toString(), clock.position, clock::seekTo))
            }
        }
        SleepMenu(sleep, song, vm) { sleep = false }
    }
}

@Composable
private fun SleepMenu(open: Boolean, song: Song?, vm: AppViewModel, onDismiss: () -> Unit) = DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
    @Composable
    fun Item(text: String, says: String, action: () -> Unit) = DropdownMenuItem(text = { Text(text) }, onClick = { onDismiss(); action(); vm.showSnack(says) })
    if (SleepTimer.active) Item("Turn off timer", "Sleep timer off") { SleepTimer.cancel() }
    listOf(15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", 90 to "1 hour 30 minutes").forEach { (minutes, label) ->
        Item(label, "Music will stop in $label") { SleepTimer.startMinutes(minutes) }
    }
    Item("End of this song", "Music will stop after this song") { SleepTimer.startEndOfSong() }
    // A linked song: stop when its group is over.
    val group = song?.let { vm.withGroup(it, vm.lists.queuePlaylist) }.orEmpty()
    if (group.size > 1) Item("End of linked group", "Music will stop after this linked group") { SleepTimer.startEndOfGroup(group.map { it.id }) }
}

/** A short centered line between the controls. */
@Composable
private fun PlayerLine(text: String, modifier: Modifier = Modifier, color: Color = AccentColor, size: TextUnit = 12.sp, weight: FontWeight? = FontWeight.SemiBold, lines: Int = 1) =
    Text(text, modifier.fillMaxWidth(), color = color, fontSize = size, fontWeight = weight, textAlign = TextAlign.Center, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
private fun LoopLine(ui: PlayerUi) {
    val start = ABLoop.startMs ?: return
    if (!ABLoop.isSet(ui.mediaId?.toString())) return
    PlayerLine(ABLoop.endMs?.let { "Looping ${formatTime(start)} – ${formatTime(it)}" } ?: "Loop from ${formatTime(start)}")
}

/** Which device plays, and what went wrong with it. */
@Composable
private fun CastLines(onDevice: () -> Unit) {
    Cast.active?.let { PlayerLine("Playing on ${it.name}", Modifier.padding(top = 4.dp).clickable(onClick = onDevice), size = 13.sp) }
    Cast.message?.let { message ->
        // e.g. "Lost connection to …"; fades after a while, or tap it.
        LaunchedEffect(message) { delay(8000); if (Cast.message == message) Cast.message = null }
        PlayerLine(message, Modifier.padding(top = 4.dp).clickable { Cast.message = null }, PlayerDim, weight = null, lines = 3)
    }
}

@Composable
private fun SleepLine() {
    val left by produceState(SleepTimer.remainingMs(), SleepTimer.endAt) { while (true) { value = SleepTimer.remainingMs(); delay(500) } }
    PlayerLine(
        left?.let { "Sleep timer: ${formatTime(it)} left" }
            ?: if (SleepTimer.endOfGroup != null) "Sleep timer: stops after this linked group" else "Sleep timer: stops after this song",
        Modifier.padding(bottom = 4.dp)
    )
}
