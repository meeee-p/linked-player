package com.linkedplayer.app

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.launch
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.core.animateDpAsState
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import android.os.SystemClock
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.clipRect
import com.linkedplayer.shared.GroupProgress
import androidx.core.view.WindowCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What's playing right now, kept up to date from the player. Shared by the mini player and Now Playing. */
@Stable
internal class PlayerUi {
    var title by mutableStateOf<String?>(null)
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var mediaId by mutableStateOf<Long?>(null)
    var playing by mutableStateOf(false)
    var durationMs by mutableLongStateOf(0L)
    var index by mutableIntStateOf(0)
    var count by mutableIntStateOf(0)
    var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    val hasSong: Boolean get() = title != null
}

@Composable
internal fun rememberPlayerUi(controller: MediaController?): PlayerUi {
    val ui = remember { PlayerUi() }
    DisposableEffect(controller) {
        if (controller == null) {
            ui.title = null
            return@DisposableEffect onDispose { }
        }
        fun sync() {
            val md = controller.mediaMetadata
            ui.count = controller.mediaItemCount
            ui.title = if (ui.count > 0) (md.title?.toString() ?: "") else null
            ui.artist = md.artist?.toString().orEmpty()
            ui.album = md.albumTitle?.toString().orEmpty()
            ui.mediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
            ui.playing = controller.isPlaying
            // Fall back to the song's known length when the stream doesn't report one.
            val d = controller.duration
            val known = controller.currentMediaItem?.mediaMetadata?.durationMs ?: 0L
            ui.durationMs = if (d == C.TIME_UNSET || d <= 0) known.coerceAtLeast(0L) else d
            ui.index = controller.currentMediaItemIndex
            ui.repeatMode = controller.repeatMode
        }
        sync()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = sync()
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }
    return ui
}

// ---------------- Mini player ----------------

@Composable
internal fun MiniPlayer(ui: PlayerUi, controller: MediaController?, onOpen: () -> Unit) {
    val title = ui.title ?: return
    val haptic = LocalHapticFeedback.current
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
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    controller?.let { if (it.isPlaying) it.pause() else it.play() }
                }) {
                    PlayPauseIcon(ui.playing, MaterialTheme.colorScheme.onSurface, 30.dp)
                }
                IconButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

// ---------------- Now Playing ----------------

private val DefaultNowPlayingBg = Color(0xFF2C2C2E)


@Composable
internal fun NowPlayingScreen(
    ui: PlayerUi, controller: MediaController?, vm: AppViewModel,
    onOpenLibrary: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    BackHandler(onBack = onClose)

    // Light status bar icons over the dark background while this is open.
    val restoreLightBars = MaterialTheme.colorScheme.background != Color.Black
    DisposableEffect(Unit) {
        val activity = ctx as? Activity
        val controllerCompat = activity?.let { WindowCompat.getInsetsController(it.window, it.window.decorView) }
        controllerCompat?.isAppearanceLightStatusBars = false
        controllerCompat?.isAppearanceLightNavigationBars = false
        onDispose {
            controllerCompat?.isAppearanceLightStatusBars = restoreLightBars
            controllerCompat?.isAppearanceLightNavigationBars = restoreLightBars
        }
    }

    // Background tinted from the album art.
    val bgTarget by produceState(DefaultNowPlayingBg, ui.mediaId, ArtCache.version) {
        val id = ui.mediaId ?: return@produceState
        val c = withContext(Dispatchers.IO) { ArtColors.backgroundFor(ctx, id) }
        value = c?.let { Color(it) } ?: DefaultNowPlayingBg
    }
    val bg by animateColorAsState(bgTarget, tween(600), label = "background")

    // Position and volume, refreshed twice a second.
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volume by remember { mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    // Smooth volume: the phone's volume step plus a fine trim inside the app (see FineVolume).
    var volumeLevel by remember { mutableFloatStateOf(FineVolume.level(volume, maxVolume)) }
    var position by remember { mutableLongStateOf(0L) }
    var bufferedTo by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(controller) {
        while (true) {
            position = controller?.currentPosition ?: 0L
            bufferedTo = controller?.bufferedPosition ?: 0L
            now = SystemClock.elapsedRealtime()
            val step = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (step != volume) {
                // Changed with the volume buttons: follow the phone's step and drop the trim.
                volume = step
                FineVolume.set(1f)
                volumeLevel = step.toFloat() / maxVolume
            }
            delay(500)
        }
    }

    var showQueue by remember { mutableStateOf(false) }
    var showCast by remember { mutableStateOf(false) }
    var showQualityInfo by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }

    // Format and quality of the playing file, for the badge.
    val audioInfo by produceState<AudioInfo?>(null, ui.mediaId) {
        value = null
        val id = ui.mediaId ?: return@produceState
        val song = vm.songById(id) ?: return@produceState
        value = withContext(Dispatchers.IO) { AudioInfoReader.read(ctx, song) }
    }
    // Drag offsets, animated back into place when a swipe doesn't go far enough.
    val scope = rememberCoroutineScope()
    val dragY = remember { Animatable(0f) }        // whole screen, when swiping down to close
    val pullUp = remember { Animatable(0f) }       // top area, when swiping up towards Up Next
    var dragTotal by remember { mutableFloatStateOf(0f) }
    val settle = spring<Float>(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)

    val white = Color.White
    val dim = Color.White.copy(alpha = 0.6f)

    // Title, artist, star and ⋮: under the cover, or at the top beside a small cover in Up Next.
    val titleRow: @Composable (Boolean) -> Unit = { compact ->
            val song = ui.mediaId?.let { id -> vm.songById(id) }
            // Tap the song name for its album, the artist for their page (when they're in the library).
            val albumId = remember(song, vm.albums) { song?.let { vm.albumIdFor(it.id) } }
            val artist = remember(song, vm.artists) { song?.let { findArtist(vm, it.artist) ?: findArtist(vm, it.albumArtist) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        ui.title.orEmpty(), color = white, fontSize = if (compact) 17.sp else 22.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = if (albumId != null) Modifier.bouncyClickable { onOpenLibrary("album/$albumId") } else Modifier
                    )
                    Text(
                        ui.artist, color = dim, fontSize = if (compact) 15.sp else 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = if (artist != null) Modifier.bouncyClickable { onOpenLibrary("artist/${artist.name}") } else Modifier
                    )
                }
                if (song != null) {
                    val isFavorite = song.id in vm.favoriteIds
                    Spacer(Modifier.width(8.dp))
                    IconButton(modifier = Modifier.size(44.dp).clearGlass(CircleShape, dark = true), onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.toggleFavorite(song)
                    }) {
                        AnimatedContent(
                            targetState = isFavorite,
                            transitionSpec = {
                                (scaleIn(initialScale = 0.3f, animationSpec = spring(dampingRatio = 0.4f)) + fadeIn()) togetherWith
                                    (scaleOut(targetScale = 0.6f) + fadeOut())
                            },
                            label = "favorite"
                        ) { fav ->
                            Icon(
                                if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = if (fav) "Remove from Favorite Songs" else "Add to Favorite Songs",
                                tint = white, modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                }
                // More: Up Next, equalizer, sleep timer and A–B loop.
                Spacer(Modifier.width(8.dp))
                Box {
                    var moreMenu by remember { mutableStateOf(false) }
                    val loopSet = ABLoop.mediaId == ui.mediaId?.toString() && ABLoop.startMs != null
                    IconButton(modifier = Modifier.size(44.dp).clearGlass(CircleShape, dark = true), onClick = { moreMenu = true }) {
                        Box {
                            Icon(Icons.Filled.MoreHoriz, contentDescription = "More", tint = white, modifier = Modifier.size(25.dp))
                            if (EqSettings.enabled || SleepTimer.active || loopSet) {
                                Box(Modifier.size(7.dp).align(Alignment.TopEnd).clip(CircleShape).background(AccentColor))
                            }
                        }
                    }
                    DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                        // Radio from the playing song (songs like it, linked groups kept whole).
                        val radioSeed = ui.mediaId?.let { id -> vm.songById(id) }
                        if (radioSeed != null) DropdownMenuItem(
                            text = { Text("Start radio") },
                            leadingIcon = { Icon(Icons.Filled.Radio, contentDescription = null) },
                            onClick = { moreMenu = false; vm.startRadio(controller, radioSeed) }
                        )
                        DropdownMenuItem(
                            text = { Text("Equalizer") },
                            leadingIcon = { Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = if (EqSettings.enabled) AccentColor else LocalContentColor.current) },
                            trailingIcon = { Text(if (EqSettings.enabled) "On" else "Off", fontSize = 13.sp) },
                            onClick = { moreMenu = false; showEqualizer = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Sleep timer") },
                            leadingIcon = { Icon(Icons.Filled.Bedtime, contentDescription = null, tint = if (SleepTimer.active) AccentColor else LocalContentColor.current) },
                            trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                            onClick = { moreMenu = false; sleepMenu = true }
                        )
                        // A–B loop: first tap marks the start, second the end, third turns it off.
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when {
                                        !loopSet -> "Loop from here (A–B)"
                                        !ABLoop.active -> "End loop here"
                                        else -> "Turn off loop"
                                    }
                                )
                            },
                            leadingIcon = { Icon(Icons.Filled.Loop, contentDescription = null, tint = if (loopSet) AccentColor else LocalContentColor.current) },
                            onClick = {
                                moreMenu = false
                                val pos = controller?.currentPosition ?: 0L
                                val id = ui.mediaId?.toString()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                when {
                                    !loopSet -> {
                                        ABLoop.mediaId = id
                                        ABLoop.startMs = pos
                                        ABLoop.endMs = null
                                        vm.showSnack("Loop starts at ${formatTime(pos)}. Choose \"End loop here\" to set the end.")
                                    }
                                    !ABLoop.active -> {
                                        val start = ABLoop.startMs ?: 0L
                                        if (pos <= start + 1000) {
                                            vm.showSnack("Let it play a little past the start, then try again")
                                        } else {
                                            ABLoop.endMs = pos
                                            controller?.seekTo(start)
                                            vm.showSnack("Looping ${formatTime(start)} – ${formatTime(pos)}")
                                        }
                                    }
                                    else -> {
                                        ABLoop.clear()
                                        vm.showSnack("Loop off")
                                    }
                                }
                            }
                        )
                    }
                    DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                        if (SleepTimer.active) {
                            DropdownMenuItem(text = { Text("Turn off timer") }, onClick = {
                                sleepMenu = false
                                SleepTimer.cancel()
                                vm.showSnack("Sleep timer off")
                            })
                        }
                        listOf(15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", 90 to "1 hour 30 minutes")
                            .forEach { (minutes, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = {
                                    sleepMenu = false
                                    SleepTimer.startMinutes(minutes)
                                    vm.showSnack("Music will stop in $label")
                                })
                            }
                        DropdownMenuItem(text = { Text("End of this song") }, onClick = {
                            sleepMenu = false
                            SleepTimer.startEndOfSong()
                            vm.showSnack("Music will stop after this song")
                        })
                        // A linked song: stop when its group is over.
                        val playing = ui.mediaId?.let { id -> vm.songById(id) }
                        val group = playing?.let { song -> vm.withGroup(song, vm.playlists.firstOrNull { it.id == QueueShuffle.playlistId }) }.orEmpty()
                        if (group.size > 1) {
                            DropdownMenuItem(text = { Text("End of linked group") }, onClick = {
                                sleepMenu = false
                                SleepTimer.startEndOfGroup(group.map { it.id })
                                vm.showSnack("Music will stop after this linked group")
                            })
                        }
                    }
                }
            }
    }


    // The blurred cover (its colors) behind everything; the plain color until it's ready, or without one.
    val wash = rememberWash(ui.mediaId, dark = true, forNowPlaying = true)
    Box(Modifier.fillMaxSize().offset { IntOffset(0, dragY.value.roundToInt()) }.background(bg)) {
    ColorWash(wash, Modifier.matchParentSize())
    Column(
        Modifier
            .fillMaxSize()
            // Swipe down to close (or to leave Up Next); swipe up to open Up Next.
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { dragTotal = 0f },
                    onDragEnd = {
                        val total = dragTotal
                        dragTotal = 0f
                        when {
                            total > 250f && showQueue -> {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showQueue = false
                                scope.launch { pullUp.animateTo(0f, settle) }
                            }
                            total > 250f -> {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onClose() // slides away from where the finger left it
                            }
                            total < -150f && !showQueue -> {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showQueue = true
                                scope.launch { pullUp.animateTo(0f, settle) }
                                scope.launch { dragY.animateTo(0f, settle) }
                            }
                            else -> {
                                scope.launch { dragY.animateTo(0f, settle) }
                                scope.launch { pullUp.animateTo(0f, settle) }
                            }
                        }
                    },
                    onDragCancel = {
                        dragTotal = 0f
                        scope.launch { dragY.animateTo(0f, settle) }
                        scope.launch { pullUp.animateTo(0f, settle) }
                    },
                ) { _, amount ->
                    dragTotal += amount
                    scope.launch {
                        when {
                            // Follow the finger down; Up Next moves its content a little either way.
                            !showQueue && dragTotal >= 0f -> { dragY.snapTo(dragTotal); pullUp.snapTo(0f) }
                            !showQueue -> pullUp.snapTo(dragTotal * 0.35f)
                            else -> pullUp.snapTo((dragTotal * 0.35f).coerceAtLeast(0f))
                        }
                    }
                }
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp)
    ) {
        // Top area: grabber and artwork (or Up Next).
        Column(Modifier.weight(1f).fillMaxWidth()) {
            Box(
                Modifier.fillMaxWidth().height(32.dp).clickable { if (showQueue) showQueue = false else onClose() },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(width = 40.dp, height = 5.dp).clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.4f))
                )
            }
            // Where the music plays from (a playlist), like the Windows app.
            val fromName = remember(ui.mediaId, vm.playlists) {
                QueueShuffle.playlistId?.let { id -> vm.playlists.firstOrNull { it.id == id }?.name }
            }
            if (fromName != null && !showQueue) {
                Text(
                    "Playing from $fromName", color = dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                )
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                    translationY = pullUp.value
                    alpha = 1f - (kotlin.math.abs(pullUp.value) / 900f).coerceIn(0f, 0.5f)
                },
                contentAlignment = Alignment.Center
            ) {
              AnimatedContent(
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
                label = "queueOrArt",
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
              ) { queue ->
                if (queue) {
                    Column(Modifier.fillMaxSize()) {
                        // The playing song at the very top; the queue below it.
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                            Box(Modifier.shadow(8.dp, RoundedCornerShape(8.dp)).clickable { showQueue = false }) {
                                Artwork(ui.mediaId, 64.dp, corner = 8.dp)
                            }
                            Spacer(Modifier.width(14.dp))
                            Box(Modifier.weight(1f)) { titleRow(true) }
                        }
                        UpNext(ui, controller, vm)
                    }
                } else {
                    // Artwork shrinks a little when paused, like Apple Music.
                    val scale by animateFloatAsState(
                        if (ui.playing) 1f else 0.82f, spring(dampingRatio = 0.6f), label = "artScale"
                    )
                    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val side = minOf(maxWidth, maxHeight)
                        Box(
                            Modifier
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .shadow(if (ui.playing) 28.dp else 10.dp, RoundedCornerShape(12.dp))
                        ) {
                            Artwork(ui.mediaId, side, corner = 12.dp)
                        }
                    }
                }
              }
            }
        }

        if (!showQueue) {
            Spacer(Modifier.height(24.dp))
            titleRow(false)
        }

        // Progress: a flat bar, with the badges between the times.
        Spacer(Modifier.height(16.dp))
        // Unknown length (rare now): keep the bar empty instead of showing it full.
        val lengthKnown = ui.durationMs > 0
        val duration = ui.durationMs.coerceAtLeast(1L)
        val fraction = scrubbing ?: if (lengthKnown) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val playingSong = ui.mediaId?.let { id -> vm.songById(id) }
        // Streamed songs: how much is downloaded. The bar shows how far ahead the player has
        // loaded; the cloud pill shows how much of the whole song is saved on the phone.
        // The server's lossless copy playing instead of the phone's compressed one (BetterCopy)?
        val betterId = remember(ui.mediaId, playingSong) { playingSong?.let { BetterCopy.streamIdFor(ctx, it.id) } }
        val playingSource = if (betterId != null) SongSource.Streaming else playingSong?.source()
        val streaming = playingSong != null && playingSource == SongSource.Streaming && Cast.active == null
        var savedFraction by remember(ui.mediaId) { mutableStateOf<Float?>(null) }
        LaunchedEffect(ui.mediaId, streaming, betterId) {
            val id = betterId ?: ui.mediaId
            if (!streaming || id == null) return@LaunchedEffect
            while (true) {
                val f = withContext(Dispatchers.IO) { StreamCache.cachedFraction(ctx, id) }
                savedFraction = f
                if (f != null && f >= 1f) break
                delay(1000)
            }
        }
        val loadedFraction = if (streaming && lengthKnown) (bufferedTo.toFloat() / duration).coerceIn(0f, 1f) else 0f
        FlatSlider(
            value = fraction,
            buffered = loadedFraction,
            onChange = { scrubbing = it },
            onFinished = {
                scrubbing?.let { if (lengthKnown) controller?.seekTo((it * duration).toLong()) }
                scrubbing = null
            },
        )
        val shownMs = (fraction * duration).toLong()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(if (lengthKnown) shownMs else position), color = dim, fontSize = 12.sp, modifier = Modifier.widthIn(min = 44.dp))
            Row(
                Modifier.weight(1f).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                audioInfo?.let { info -> QualityBadge(info, Modifier.weight(1f, fill = false)) { showQualityInfo = true } }
                // How many times you've played it (the usual play rule).
                if (playingSong != null) {
                    val n = vm.playCount(playingSong)
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Headphones, contentDescription = null, tint = dim, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when (n) { 0 -> "1st play"; 1 -> "Played once"; else -> "Played $n times" },
                            color = dim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        )
                    }
                }
                if (playingSong != null && vm.hasStreaming) {
                    val saved = if (streaming) savedFraction ?: 0f else null
                    SourceBadge(playingSource ?: playingSong.source(), saved, Modifier.fillMaxHeight()) { source ->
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
            Text(
                if (lengthKnown) "-" + formatTime(ui.durationMs - shownMs) else "--:--", color = dim, fontSize = 12.sp,
                textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 44.dp)
            )
        }

        // Transport controls
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); controller?.seekToPrevious() }, modifier = Modifier.size(64.dp)) {
                Icon(Icons.Filled.FastRewind, contentDescription = "Previous", tint = white, modifier = Modifier.size(44.dp))
            }
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    controller?.let { if (it.isPlaying) it.pause() else it.play() }
                },
                modifier = Modifier.size(64.dp)
            ) {
                // The same size as previous and next (the owner's choice on every app).
                PlayPauseIcon(ui.playing, white, 48.dp)
            }
            IconButton(onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); controller?.seekToNext() }, modifier = Modifier.size(64.dp)) {
                Icon(Icons.Filled.FastForward, contentDescription = "Next", tint = white, modifier = Modifier.size(44.dp))
            }
        }

        // Volume: the phone's, or the DLNA device's while casting.
        Spacer(Modifier.height(8.dp))
        val castTo = Cast.active
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = null, tint = dim.copy(alpha = 0.45f), modifier = Modifier.size(18.dp))
            if (castTo != null) {
                FlatSlider(
                    value = (Cast.volume.coerceAtLeast(0) / 100f),
                    onChange = { Cast.setVolume((it * 100).toInt()) },
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                    subtle = true,
                )
            } else FlatSlider(
                value = volumeLevel,
                onChange = {
                    volumeLevel = it
                    val (step, trim) = FineVolume.split(it, maxVolume)
                    if (step != volume) {
                        volume = step
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                    }
                    FineVolume.set(trim)
                },
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                subtle = true,
            )
            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = dim.copy(alpha = 0.45f), modifier = Modifier.size(18.dp))
        }
        LinkedGroupStrip(ui, controller, vm, position)

        val loopStart = ABLoop.startMs
        if (ABLoop.mediaId == ui.mediaId?.toString() && loopStart != null) {
            val loopEnd = ABLoop.endMs
            Text(
                if (loopEnd != null) "Looping ${formatTime(loopStart)} – ${formatTime(loopEnd)}" else "Loop from ${formatTime(loopStart)}",
                color = AccentColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
        }
        if (castTo != null) {
            Text(
                "Playing on ${castTo.name}", color = AccentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clickable { showCast = true }
            )
        }
        Cast.message?.let { msg ->
            // e.g. "Lost connection to …"; fades after a while, or tap it.
            LaunchedEffect(msg) { delay(8000); if (Cast.message == msg) Cast.message = null }
            Text(
                msg, color = dim, fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clickable { Cast.message = null }
            )
        }
        // Play on another device in the middle (like AirPlay); queue button bottom right
        // (Up Next also opens by swiping up).
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(48.dp)) // balances the queue button, so the cast button sits in the middle
            Spacer(Modifier.weight(1f))
            CastButton(tint = dim) { showCast = true }
            Spacer(Modifier.weight(1f))
            ToggleChip(on = showQueue, onClick = { showQueue = !showQueue }) {
                Icon(
                    Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = if (showQueue) "Hide up next" else "Show up next",
                    tint = if (showQueue) white else dim
                )
            }
        }
        if (SleepTimer.active) {
            val left = SleepTimer.endAt?.let { (it - now).coerceAtLeast(0) }
            Text(
                if (left != null) "Sleep timer: ${formatTime(left)} left"
                else if (SleepTimer.endOfGroup != null) "Sleep timer: stops after this linked group"
                else "Sleep timer: stops after this song",
                color = AccentColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
            )
        }
    }
    }

    if (showEqualizer) EqualizerDialog { showEqualizer = false }
    if (showCast) CastDialog { showCast = false }
    val info = audioInfo
    if (showQualityInfo && info != null) QualityDialog(info) { showQualityInfo = false }
}

// ---------------- Linked group strip ----------------

/**
 * A linked song's group under the volume: one box per song, the playing one lit in the group's
 * color; tap another to play it (when it's in the queue near this one). Same as the Windows app.
 */
@Composable
private fun LinkedGroupStrip(ui: PlayerUi, controller: MediaController?, vm: AppViewModel, positionMs: Long) {
    val id = ui.mediaId ?: return
    val playlist = QueueShuffle.playlistId?.let { pid -> vm.playlists.firstOrNull { it.id == pid } }
    val found = remember(id, vm.groups, playlist, vm.groupArtColors, vm.artColorsEnabled) {
        val canonical = Dedup.canonical(id)
        playlist?.groups?.withIndex()?.firstOrNull { (_, g) -> id in g.songIds || canonical in g.songIds }?.let { (i, g) -> g to groupColor(vm, vm.groups.size + i, g) }
            ?: vm.groups.withIndex().firstOrNull { (_, g) -> id in g.songIds || canonical in g.songIds }?.let { (i, g) -> g to groupColor(vm, i, g) }
    } ?: return
    val (group, color) = found
    if (group.songIds.size < 2) return
    // The playing song's box, deep enough for its white title whatever the group's color.
    val lit = remember(color) { opaque(GlassColors.legible(color.rgb(), GlassColors.WHITE)) }
    Spacer(Modifier.height(10.dp))
    Column(Modifier.fillMaxWidth().clearGlass(RoundedCornerShape(20.dp), dark = true).padding(6.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (songId in group.songIds) {
            val playing = songId == id || songId == Dedup.canonical(id)
            val title = vm.songById(songId)?.title ?: "Missing song"
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (playing) lit else Color.White.copy(alpha = 0.09f))
                    .clickable(enabled = !playing) {
                        val c = controller ?: return@clickable
                        // The group's songs sit next to the playing one in the queue.
                        val here = c.currentMediaItemIndex
                        val near = (maxOf(0, here - group.songIds.size)..minOf(c.mediaItemCount - 1, here + group.songIds.size))
                            .firstOrNull { c.getMediaItemAt(it).mediaId.toLongOrNull()?.let { m -> m == songId || Dedup.canonical(m) == songId } == true }
                        if (near != null) c.seekTo(near, 0) else vm.showSnack("That song isn't in the queue")
                    }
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
    Column(Modifier.padding(horizontal = 6.dp)) { GroupProgressBar(group, color, ui, positionMs, controller, vm) }
    }
}

/**
 * The linked group's progress, under its songs: one piece per song (as long as the song), filled as
 * the group plays, with the group's name and its time played and left. It covers only the group's
 * songs queued together around the playing one, in the group's order ([GroupProgress.queueRun]),
 * and hides when there aren't two; the queue keeps played songs, so going back doesn't change it.
 * Drag it (or tap it) to move through those songs.
 */
@Composable
private fun GroupProgressBar(
    group: LinkGroup, color: Color, ui: PlayerUi, positionMs: Long,
    controller: MediaController?, vm: AppViewModel,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val c = controller ?: return
    val ids = group.songIds
    val here = c.currentMediaItemIndex
    val lo = maxOf(0, here - ids.size)
    val hi = minOf(c.mediaItemCount - 1, here + ids.size)
    if (here !in lo..hi) return
    val window = (lo..hi).map { i ->
        c.getMediaItemAt(i).mediaId.toLongOrNull()?.let { m -> if (m in ids) m else Dedup.canonical(m) } ?: Long.MIN_VALUE
    }
    val run = GroupProgress.queueRun(window, here - lo, ids) ?: return
    val at = here - lo - run.first
    val lengths = run.mapIndexed { k, wi -> if (k == at && ui.durationMs > 0) ui.durationMs else (vm.songById(window[wi])?.durationMs ?: 0L) }
    val name = com.linkedplayer.shared.LinkedNames.shown(group.name, ids.mapNotNull { vm.songById(it)?.title })
    val total = GroupProgress.totalMs(lengths)
    val fraction = dragging?.toDouble() ?: GroupProgress.fraction(lengths, at, positionMs)
    val thickness by animateDpAsState(if (dragging != null) 9.dp else 5.dp, label = "groupBar")
    val dim = Color.White.copy(alpha = 0.6f)
    fun go(f: Float) {
        val spot = GroupProgress.spotAt(lengths, f.toDouble())
        if (spot.index == at) c.seekTo(spot.positionMs) else c.seekTo(lo + run.first + spot.index, spot.positionMs)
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
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(thickness)) {
            val gap = 3.dp.toPx()
            val usable = (size.width - gap * (lengths.size - 1).coerceAtLeast(0)).coerceAtLeast(1f)
            val filled = (fraction * size.width).toFloat()
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2, size.height / 2)
            var x = 0f
            for (len in lengths) {
                val w = (if (total > 0) usable * len.coerceAtLeast(0) / total.toFloat() else usable / lengths.size).coerceAtLeast(2f)
                drawRoundRect(Color.White.copy(alpha = 0.2f), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(w, size.height), r)
                val fw = (filled - x).coerceIn(0f, w)
                if (fw > 0f) {
                    clipRect(left = x, top = 0f, right = x + fw, bottom = size.height) {
                        drawRoundRect(color.copy(alpha = if (dragging != null) 1f else 0.9f), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(w, size.height), r)
                    }
                }
                x += w + gap
            }
        }
    }
    val playedMs = (fraction * total).toLong()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(playedMs), color = dim, fontSize = 11.sp)
        Text(name, color = dim, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("-" + formatTime((total - playedMs).coerceAtLeast(0)), color = dim, fontSize = 11.sp)
    }
}

// ---------------- Quality badge ----------------

/** Badge colors: yellow for CD quality or better, then green, orange, red. */
internal fun QualityTier.color(): Color = when (this) {
    QualityTier.Lossless -> Color(0xFFFFD60A)
    QualityTier.High -> Color(0xFF30D158)
    QualityTier.Medium -> Color(0xFFFF9F0A)
    QualityTier.Low -> Color(0xFFFF453A)
}

@Composable
private fun QualityBadge(info: AudioInfo, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val color = info.tier.color()
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .clip(shape)
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.55f), shape)
            .bouncyClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(info.shortBadge, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Where the playing song comes from, as a pill the same height as the quality badge. Tap for words.
 * - Downloaded: the only filled pill, with the same check-arrow as downloaded songs in lists.
 *   Check marks and "downloaded" are kept for real downloads.
 * - Streaming: an outlined cloud (as in song lists). While the song is still loading, a small ring
 *   fills up beside it ([saved], 0–1, from the temporary stream cache); then it's just the cloud.
 * - On the phone: an outlined phone.
 */
@Composable
private fun SourceBadge(source: SongSource, saved: Float?, modifier: Modifier = Modifier, onClick: (SongSource) -> Unit) {
    val color = Color.White.copy(alpha = 0.75f)
    val shape = RoundedCornerShape(50)
    val kept = source == SongSource.Downloaded
    Box(
        modifier.clip(shape)
            .background(if (kept) Color.White.copy(alpha = 0.85f) else color.copy(alpha = 0.12f))
            .border(1.dp, if (kept) Color.Transparent else color.copy(alpha = 0.35f), shape)
            .bouncyClickable { onClick(source) }
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        val loading = source == SongSource.Streaming && saved != null && saved < 1f
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when (source) {
                    SongSource.Device -> Icons.Filled.PhoneAndroid
                    SongSource.Downloaded -> Icons.Filled.DownloadDone
                    SongSource.Streaming -> Icons.Outlined.Cloud
                },
                contentDescription = source.label,
                tint = if (kept) Color.Black.copy(alpha = 0.8f) else color,
                modifier = Modifier.size(14.dp)
            )
            AnimatedVisibility(loading) {
                val shown by animateFloatAsState(saved ?: 0f, label = "saved")
                CircularProgressIndicator(
                    progress = { shown.coerceIn(0.02f, 1f) },
                    color = color, trackColor = color.copy(alpha = 0.25f), strokeWidth = 1.5.dp,
                    modifier = Modifier.padding(start = 5.dp).size(11.dp)
                )
            }
        }
    }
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

@Composable
private fun QualityDialog(info: AudioInfo, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Audio quality") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(info.tier.color()))
                    Spacer(Modifier.width(8.dp))
                    Text(info.tier.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(info.tier.explanation, fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                Text(com.linkedplayer.shared.AudioFormat.describe(info.codec), fontSize = 14.sp, color = Secondary, modifier = Modifier.padding(bottom = 12.dp))
                info.details.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(label, fontSize = 15.sp, color = Secondary, modifier = Modifier.weight(1f))
                        Text(value, fontSize = 15.sp)
                    }
                }
                if (!info.lossless && info.mp3EquivalentKbps != null && info.codec != "MP3") {
                    Text(
                        "${info.codec} at ${info.kbps} kbps sounds about like ${info.mp3EquivalentKbps} kbps MP3.",
                        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 8.dp)
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                // Glitches while playing this song, to help track down crackles or gaps.
                Text("This song so far", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    "Audio dropouts" to PlaybackHealth.dropouts,
                    "Waits for data" to PlaybackHealth.waits,
                    "Connection retries" to PlaybackHealth.connectionErrors,
                ).forEach { (label, n) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(label, fontSize = 15.sp, color = Secondary, modifier = Modifier.weight(1f))
                        Text(n.toString(), fontSize = 15.sp, color = if (n > 0) AccentColor else Color.Unspecified)
                    }
                }
                Text(
                    "Dropouts are tiny gaps when the phone was too busy to keep the sound going. " +
                        "Waits are pauses while more of a streamed song arrives.",
                    fontSize = 12.sp, color = Secondary, modifier = Modifier.padding(top = 4.dp)
                )
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                QualityTier.entries.forEach { tier ->
                    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(tier.color()))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when (tier) {
                                QualityTier.Lossless -> "CD quality or better (lossless)"
                                QualityTier.High -> "High: about 256 kbps MP3 or better"
                                QualityTier.Medium -> "Medium: between 128 and 256 kbps MP3"
                                QualityTier.Low -> "Low: 128 kbps MP3 or worse"
                            },
                            fontSize = 13.sp, color = Secondary
                        )
                    }
                }
            }
        },
        confirmButton = { RedTextButton("Done", onClick = onDismiss) }
    )
}

/** One row in Up Next. [uid] stays the same while rows are dragged around. */
private class QueueRow(val uid: Int, val item: MediaItem)

private class HistoryRow(val uid: Int, val at: Long, val song: Song)

/** "just now", "5 min ago", "2 hr ago", "yesterday", "3 days ago". */
internal fun playedAgo(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} hr ago"
        min < 48 * 60 -> "yesterday"
        else -> "${min / (24 * 60)} days ago"
    }
}

/** Shuffle / repeat in Up Next: a wide rounded button, light when on. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QueueToggle(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = if (on) 0.8f else 0.14f))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** A round button that gets a soft highlight while its mode is on. */
@Composable
private fun ToggleChip(on: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(48.dp).clearGlass(CircleShape, dark = true)
            .background(if (on) Color.White.copy(alpha = 0.18f) else Color.Transparent)
            .bouncyClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
private fun UpNext(ui: PlayerUi, controller: MediaController?, vm: AppViewModel) {
    val haptic = LocalHapticFeedback.current
    // Rebuilt when the song, queue length or shuffle changes; reordered in place while dragging.
    var rows by remember(ui.index, ui.count, controller, QueueShuffle.version) {
        val c = controller
        val start = (c?.currentMediaItemIndex ?: 0) + 1
        val end = minOf(c?.mediaItemCount ?: 0, start + 200)
        mutableStateOf((start until end).mapIndexed { i, idx -> QueueRow(i, c!!.getMediaItemAt(idx)) })
    }
    val firstIndex = (controller?.currentMediaItemIndex ?: 0) + 1
    // Link bars, as on the song pages: the queue's playlist links win over library-wide ones.
    val queuePlaylist = QueueShuffle.playlistId?.let { pid -> vm.playlists.firstOrNull { it.id == pid } }
    val tags = remember(vm.groups, queuePlaylist, vm.groupArtColors, vm.artColorsEnabled) { groupTagsFor(vm, queuePlaylist) }
    fun tagOf(row: QueueRow?): GroupTag? =
        row?.item?.mediaId?.toLongOrNull()?.let { id -> tags[id] ?: tags[Dedup.canonical(id)] }
    // Long-press songs in the queue, tap others in order, then Link: links them everywhere and
    // puts them together in the queue, after the first one picked.
    val picking = remember { mutableStateListOf<Int>() }
    LaunchedEffect(ui.index, ui.count, QueueShuffle.version) { picking.clear() }
    fun linkPicked() {
        val c = controller ?: return
        val picked = picking.mapNotNull { uid -> rows.indexOfFirst { it.uid == uid }.takeIf { it >= 0 } }
        val ids = picked.mapNotNull { rows[it].item.mediaId.toLongOrNull() }
        if (ids.size < 2) { vm.showSnack("Select at least 2 songs to link"); return }
        vm.link(ids)
        // Gather them in the queue: each picked song moves right after the one before it.
        val order = rows.map { it.uid }.toMutableList()
        for (k in 1 until picking.size) {
            val prev = order.indexOf(picking[k - 1])
            val from = order.indexOf(picking[k])
            if (prev < 0 || from < 0) continue
            val to = if (from > prev) prev + 1 else prev
            if (from != to) {
                c.moveMediaItem(firstIndex + from, firstIndex + to)
                order.add(to, order.removeAt(from))
            }
        }
        picking.clear()
    }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { PlayHistory.load(ctx) }
    // History sits above the queue, like Apple Music: scroll up to see what played before.
    // The song playing now isn't history yet: it's shown as Now Playing.
    val history = remember(PlayHistory.entries, PlayHistory.current, vm.songs) {
        val current = PlayHistory.current
        PlayHistory.entries.filter { it !== current }.takeLast(100)
            .mapIndexedNotNull { i, e -> vm.songById(e.songId)?.let { HistoryRow(i, e.at, it) } }
    }
    // Opens at the queue; history is one scroll up.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (history.isEmpty()) 0 else history.size + 1)
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val f = rows.indexOfFirst { it.uid == from.key }
        val t = rows.indexOfFirst { it.uid == to.key }
        if (f >= 0 && t >= 0) {
            rows = rows.toMutableList().apply { add(t, removeAt(f)) }
            controller?.moveMediaItem(firstIndex + f, firstIndex + t)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    // Between History and the queue, the list settles on the queue (the playing song is just above
    // it): when you scroll from History towards the queue and let go near it, or pull a little
    // History into view from the queue and let go. Same as the iPhone.
    val anchorIndex = if (history.isEmpty()) 0 else history.size + 1
    var anchorAtStart by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(listState, anchorIndex) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            val info = listState.layoutInfo
            val y = info.visibleItemsInfo.firstOrNull { it.key == "queueHeader" }?.offset
            if (scrolling) { anchorAtStart = y; return@collect }
            val start = anchorAtStart
            anchorAtStart = null
            if (y == null || history.isEmpty()) return@collect
            val height = info.viewportSize.height
            val cameFromHistory = (start ?: 0) > 4
            val snap = (y > 4 && y < height / 2) || (cameFromHistory && y < -4 && y > -height * 35 / 100)
            if (snap) {
                listState.animateScrollToItem(anchorIndex)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    // From the playlist it came from, when it did.
    val from = QueueShuffle.playlistId?.let { id -> vm.playlists.firstOrNull { it.id == id }?.name }
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(4.dp))
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            if (history.isNotEmpty()) {
                item(key = "historyHeader") {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("History", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            PlayHistory.clear(ctx)
                        }) { Text("Clear", color = AccentColor) }
                    }
                }
                items(history, key = { "h${it.uid}" }) { h ->
                    Row(
                        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(8.dp))
                            .clickable {
                                // Play it again now, without losing the rest of the queue.
                                val c = controller ?: return@clickable
                                if (c.mediaItemCount == 0) c.playList(listOf(h.song))
                                else {
                                    c.addMediaItem(c.currentMediaItemIndex + 1, h.song.toMediaItem())
                                    c.seekToNextMediaItem()
                                    c.play()
                                }
                            }
                            .graphicsLayer { alpha = 0.7f },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Artwork(h.song.id, 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(h.song.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                h.song.artist + " · " + playedAgo(h.at), color = Color.White.copy(alpha = 0.6f),
                                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            item(key = "queueHeader") {
                Column(Modifier.padding(top = if (history.isNotEmpty()) 12.dp else 0.dp)) {
                    // Shuffle (tap; hold for Smart shuffle) and repeat, like Apple Music's queue.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Shuffle: choose plain or smart shuffle, or turn it off.
                        Box(Modifier.weight(1f)) {
                            var shuffleMenu by remember { mutableStateOf(false) }
                            QueueToggle(
                                on = QueueShuffle.on,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (QueueShuffle.on) QueueShuffle.turnOff(vm, controller) else QueueShuffle.shuffle(vm, controller, smart = vm.smartShuffle)
                                },
                                onLongClick = { shuffleMenu = true },
                            ) {
                                Icon(
                                    if (QueueShuffle.on && vm.smartShuffle) Icons.Filled.AutoAwesome else Icons.Filled.Shuffle,
                                    contentDescription = if (QueueShuffle.on) "Shuffle on" else "Shuffle off",
                                    tint = if (QueueShuffle.on) Color.Black.copy(alpha = 0.75f) else Color.White
                                )
                            }
                            DropdownMenu(expanded = shuffleMenu, onDismissRequest = { shuffleMenu = false }) {
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Shuffle")
                                            Text("Random order. Linked songs stay together.", fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f))
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Filled.Shuffle, contentDescription = null) },
                                    trailingIcon = { if (QueueShuffle.on && !vm.smartShuffle) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                                    onClick = {
                                        shuffleMenu = false
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        QueueShuffle.shuffle(vm, controller, smart = false)
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("Smart shuffle")
                                            Text("Spreads artists out and favors songs you haven't heard in a while.", fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f))
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
                                    trailingIcon = { if (QueueShuffle.on && vm.smartShuffle) Icon(Icons.Filled.Check, contentDescription = "Selected") },
                                    onClick = {
                                        shuffleMenu = false
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        QueueShuffle.shuffle(vm, controller, smart = true)
                                    }
                                )
                                if (QueueShuffle.on) {
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Shuffle off") },
                                        leadingIcon = { Icon(Icons.Filled.Close, contentDescription = null) },
                                        onClick = {
                                            shuffleMenu = false
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            QueueShuffle.turnOff(vm, controller)
                                        }
                                    )
                                }
                            }
                        }
                        // Repeat: off → all → one.
                        val repeatOn = ui.repeatMode != Player.REPEAT_MODE_OFF
                        QueueToggle(on = repeatOn, modifier = Modifier.weight(1f), onClick = {
                            val next = when (ui.repeatMode) {
                                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                else -> Player.REPEAT_MODE_OFF
                            }
                            controller?.repeatMode = next
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }) {
                            Icon(
                                if (ui.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                                contentDescription = when (ui.repeatMode) {
                                    Player.REPEAT_MODE_ONE -> "Repeat one"
                                    Player.REPEAT_MODE_ALL -> "Repeat all"
                                    else -> "Repeat off"
                                },
                                tint = if (repeatOn) Color.Black.copy(alpha = 0.75f) else Color.White
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Continue Playing", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            if (from != null) Text("From $from", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                        }
                        // Save the playing song and everything after it as a new playlist.
                        var saving by remember { mutableStateOf(false) }
                        ToggleChip(on = false, onClick = { saving = true }) {
                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Save Up Next as a playlist", tint = Color.White.copy(alpha = 0.6f))
                        }
                        if (saving) {
                            var name by remember { mutableStateOf("") }
                            AlertDialog(
                                onDismissRequest = { saving = false },
                                title = { Text("Save as playlist") },
                                text = {
                                    Column {
                                        Text("The playing song and everything after it, in this order.", fontSize = 14.sp, color = Secondary)
                                        Spacer(Modifier.height(8.dp))
                                        OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text("Playlist name") })
                                    }
                                },
                                confirmButton = {
                                    RedTextButton("Save", enabled = name.isNotBlank()) {
                                        val c = controller
                                        if (c != null) {
                                            val ids = (c.currentMediaItemIndex until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() }
                                            vm.createPlaylist(name, ids)
                                        }
                                        saving = false
                                    }
                                },
                                dismissButton = { RedTextButton("Cancel") { saving = false } }
                            )
                        }
                    }
                    if (picking.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.12f)).padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { picking.clear() }) { Text("Cancel", color = Color.White) }
                            Text("${picking.size} selected", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                            TextButton(onClick = { linkPicked() }) {
                                Icon(Icons.Filled.Link, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Link", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (rows.isEmpty()) {
                        Text("Nothing else in the queue.", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, modifier = Modifier.padding(vertical = 8.dp))
                    }
                }
            }
            items(rows, key = { it.uid }) { row ->
                ReorderableItem(reorderState, key = row.uid) { dragging ->
                    val lift by animateDpAsState(if (dragging) 8.dp else 0.dp, label = "lift")
                    Row(
                        Modifier.fillMaxWidth().height(56.dp)
                            .shadow(lift, RoundedCornerShape(8.dp))
                            .background(if (dragging) Color.White.copy(alpha = 0.12f) else Color.Transparent, RoundedCornerShape(8.dp))
                            .combinedClickable(
                                onClick = {
                                    if (DragGuard.blocks()) {
                                        // Just let go of a drag: not a tap.
                                    } else if (picking.isNotEmpty()) {
                                        if (row.uid in picking) picking.remove(row.uid) else picking.add(row.uid)
                                    } else {
                                        val i = rows.indexOf(row)
                                        if (i >= 0) controller?.seekTo(firstIndex + i, 0L)
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (row.uid !in picking) picking.add(row.uid)
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val i = rows.indexOf(row)
                        val tag = tagOf(row)
                        GroupBar(
                            tag?.color,
                            joinTop = !dragging && tag != null && tagOf(rows.getOrNull(i - 1))?.groupId == tag.groupId,
                            joinBottom = !dragging && tag != null && tagOf(rows.getOrNull(i + 1))?.groupId == tag.groupId,
                            inset = 8.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(contentAlignment = Alignment.Center) {
                            Artwork(row.item.mediaId.toLongOrNull(), 44.dp)
                            val n = picking.indexOf(row.uid)
                            if (n >= 0) {
                                Box(
                                    Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                                        Text("${n + 1}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                row.item.mediaMetadata.title?.toString().orEmpty(), color = Color.White, fontSize = 15.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                row.item.mediaMetadata.artist?.toString().orEmpty(), color = Color.White.copy(alpha = 0.6f),
                                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = {
                            val i = rows.indexOf(row)
                            if (i >= 0) controller?.removeMediaItem(firstIndex + i)
                        }) {
                            Icon(Icons.Filled.RemoveCircleOutline, contentDescription = "Remove from queue", tint = Color.White.copy(alpha = 0.6f))
                        }
                        DragHandle("Drag to reorder", Color.White.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}
