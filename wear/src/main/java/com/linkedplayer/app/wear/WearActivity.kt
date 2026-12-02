package com.linkedplayer.app.wear

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.*
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.abs

internal val WearAccent = Color(0xFFB48CFF)
private val Accent = WearAccent

class WearActivity : ComponentActivity() {
    private lateinit var player: WatchPlayer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) com.linkedplayer.shared.DebugLog.info("app", "Opened; ${WatchLibrary.data.songs.size} songs on the watch, streaming " + if (WatchLibrary.data.server != null) "set up" else "off")
        val link = PhoneLink(this)
        player = WatchPlayer(this)
        SyncState.load(this)
        thread { WatchLibrary.load(applicationContext) }
        maybeSync()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            // For the "Copying music" progress notification.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // Overnight sync while charging on Wi-Fi.
        NightlySyncWorker.schedule(applicationContext)
        setContent {
            MaterialTheme(colors = Colors(primary = Accent, secondary = Accent)) {
                val nav = rememberSwipeDismissableNavController()
                // Screens asked for from outside (notification, Tile, watch-face shortcut).
                val request = navRequest.value
                LaunchedEffect(request) {
                    if (request != null) {
                        nav.navigate(request)
                        navRequest.value = null
                    }
                }
                SwipeDismissableNavHost(navController = nav, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
                            player,
                            onWatchNow = { nav.navigate("watchNow") },
                            onLibrary = { nav.navigate("lib") },
                            onPhone = { nav.navigate("now") },
                        )
                    }
                    composable("watchNow") {
                        WatchNowPlaying(player, onLibrary = { nav.navigate("lib") }, onQueue = { nav.navigate("queue") })
                    }
                    composable("queue") { WatchQueueScreen(player, onJumped = { nav.popBackStack() }) }
                    composable("lib") { WatchLibraryScreen(onOpen = { nav.navigate(it) }) }
                    composable("lists/{kind}") { entry ->
                        WatchListsScreen(entry.arguments?.getString("kind") ?: "albums", onOpen = { nav.navigate(it) })
                    }
                    composable("list/{kind}/{key}") { entry ->
                        WatchSongsScreen(
                            entry.arguments?.getString("kind") ?: "songs",
                            Uri.decode(entry.arguments?.getString("key") ?: "-"),
                            player,
                            onPlayed = { nav.navigate("watchNow") { popUpTo("home") } },
                        )
                    }
                    composable("now") {
                        NowPlaying(link, onBrowse = { nav.navigate("browse/" + Uri.encode("root") + "/" + Uri.encode("Library")) })
                    }
                    composable("browse/{id}/{title}") { entry ->
                        val id = Uri.decode(entry.arguments?.getString("id") ?: "root")
                        val title = Uri.decode(entry.arguments?.getString("title") ?: "")
                        Browse(
                            link, id, title,
                            onOpen = { e -> nav.navigate("browse/" + Uri.encode(e.id) + "/" + Uri.encode(e.title.ifBlank { " " })) },
                            onPlayed = { nav.popBackStack("now", inclusive = false) },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        handleOpen()
        // Favorites and plays waiting for the phone.
        Outbox.flushSoon(this)
        maybeSync()
    }

    /** A screen to open, set from [EXTRA_OPEN]. */
    private val navRequest = androidx.compose.runtime.mutableStateOf<String?>(null)

    /**
     * EXTRA_OPEN: "watchNow" opens Now Playing; "shuffleFavorites" (Tile, watch-face shortcut)
     * shuffles Favorite Songs on the watch, or everything if there are none.
     */
    private fun handleOpen() {
        val open = intent?.getStringExtra(EXTRA_OPEN) ?: return
        intent?.removeExtra(EXTRA_OPEN)
        when (open) {
            "watchNow" -> navRequest.value = "watchNow"
            "shuffleFavorites" -> thread {
                val lib = WatchLibrary.snapshot(applicationContext)
                runOnUiThread {
                    val songs = lib.songsFor(lib.favorites).ifEmpty { lib.songs }
                    if (songs.isNotEmpty()) {
                        player.play(WatchShuffle.shuffle(songs, lib.groups, lib.smartShuffle))
                        navRequest.value = "watchNow"
                    }
                }
            }
        }
    }

    /** Syncs when the phone asked for it, or when the last sync was a while ago. */
    private fun maybeSync() {
        val prefs = SyncState.prefs(this)
        val pending = prefs.getBoolean("pending", false)
        val stale = System.currentTimeMillis() - prefs.getLong("lastSync", 0L) > 10 * 60_000L
        if ((pending || stale) && !SyncState.running) {
            prefs.edit().putBoolean("pending", false).apply()
            SyncService.start(this)
        }
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN = "open"
    }
}

/** Polls the phone once a second while the watch screen is on. */
@Composable
private fun rememberPhoneState(link: PhoneLink): Pair<PhoneState?, Boolean> {
    var state by remember { mutableStateOf<PhoneState?>(null) }
    var reachable by remember { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    state = link.state()
                    reachable = true
                } catch (e: Exception) {
                    reachable = false
                }
                delay(1000)
            }
        }
    }
    return state to reachable
}

@Composable
private fun NowPlaying(link: PhoneLink, onBrowse: () -> Unit) {
    val (polled, reachable) = rememberPhoneState(link)
    var local by remember { mutableStateOf<PhoneState?>(null) }
    // A button press shows its result right away instead of waiting for the next poll.
    LaunchedEffect(polled) { local = null }
    val state = local ?: polled
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    fun send(action: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch { runCatching { link.control(action) }.onSuccess { local = it } }
    }

    // Album art behind everything, faded.
    var art by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(state?.id) {
        val id = state?.id
        art = if (id.isNullOrEmpty()) null else runCatching { link.art(id) }.getOrNull()
    }

    // The crown changes the phone's volume; a ring shows the level for a moment.
    val focus = remember { FocusRequester() }
    var turned by remember { mutableFloatStateOf(0f) }
    var showVolume by remember { mutableStateOf(false) }
    var volumeTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(volumeTick) {
        if (volumeTick > 0) {
            showVolume = true
            delay(1500)
            showVolume = false
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Scaffold(timeText = { TimeText() }) {
        Box(
            Modifier.fillMaxSize()
                .onRotaryScrollEvent {
                    turned += it.verticalScrollPixels
                    if (abs(turned) > 48f) {
                        send(if (turned > 0) "volup" else "voldown")
                        turned = 0f
                        volumeTick++
                    }
                    true
                }
                .focusRequester(focus)
                .focusable(),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(art, label = "art") { image ->
                if (image != null) {
                    Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.45f)
                }
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.8f)))
                )
            )

            // Song progress (or volume, while turning the crown) around the edge.
            val s = state
            val progress = if (s != null && s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
            val ring by animateFloatAsState(
                if (showVolume && s != null) s.volume.toFloat() / s.maxVolume else progress, label = "ring"
            )
            CircularProgressIndicator(
                progress = ring,
                modifier = Modifier.fillMaxSize().padding(2.dp),
                startAngle = 300f, endAngle = 240f,
                strokeWidth = 4.dp,
                indicatorColor = if (showVolume) Color.White else Accent,
                trackColor = Color.White.copy(alpha = 0.15f),
            )
            AnimatedVisibility(showVolume, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp)) {
                Text("Volume ${s?.volume ?: 0}", fontSize = 12.sp, color = Color.White)
            }

            when {
                !reachable && s == null -> Message("Can't reach your phone", "Make sure Linked Player is installed on it and Bluetooth is on.")
                s == null -> CircularProgressIndicator(Modifier.size(32.dp), indicatorColor = Accent)
                !s.hasSong -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing playing", fontSize = 15.sp, color = Color.White)
                    Spacer(Modifier.height(10.dp))
                    Chip(
                        label = { Text("Library") },
                        icon = { Icon(Icons.Filled.LibraryMusic, null) },
                        onClick = onBrowse,
                        colors = ChipDefaults.primaryChipColors(),
                    )
                }
                else -> Column(
                    Modifier.padding(horizontal = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        s.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
                    )
                    Text(
                        s.artist, fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { send("prev") }, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
                            Icon(Icons.Filled.SkipPrevious, "Previous")
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { send("toggle") }, modifier = Modifier.size(ButtonDefaults.LargeButtonSize)) {
                            Icon(if (s.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.playing) "Pause" else "Play", Modifier.size(30.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { send("next") }, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
                            Icon(Icons.Filled.SkipNext, "Next")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CompactButton(onClick = { send("fav") }, colors = ButtonDefaults.secondaryButtonColors()) {
                            Icon(
                                if (s.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                                if (s.favorite) "Remove from favorites" else "Add to favorites",
                                tint = if (s.favorite) Accent else Color.White
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        CompactButton(onClick = onBrowse, colors = ButtonDefaults.secondaryButtonColors()) {
                            Icon(Icons.AutoMirrored.Filled.QueueMusic, "Library")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String) {
    Column(Modifier.padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 15.sp, color = Color.White, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(detail, fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center)
    }
}

/** One folder of the library: tap a folder to open it, or a song or Shuffle to play. */
@Composable
private fun Browse(link: PhoneLink, id: String, title: String, onOpen: (Entry) -> Unit, onPlayed: () -> Unit) {
    val items = remember { mutableStateListOf<Entry>() }
    var total by remember { mutableIntStateOf(-1) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()
    val haptic = LocalHapticFeedback.current

    suspend fun loadMore() {
        if (loading || (total >= 0 && items.size >= total)) return
        loading = true
        try {
            val page = link.browse(id, items.size)
            items.addAll(page.items)
            total = page.total
            failed = false
        } catch (e: Exception) {
            failed = true
        }
        loading = false
    }
    LaunchedEffect(id) { loadMore() }
    // Fetch the next page as the end comes into view.
    val nearEnd by remember { derivedStateOf { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - 6 } }
    LaunchedEffect(nearEnd, items.size) { if (nearEnd && total > items.size) loadMore() }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text(title.trim(), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
            when {
                failed && items.isEmpty() -> item {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Can't reach your phone", textAlign = TextAlign.Center, fontSize = 14.sp)
                        Spacer(Modifier.height(8.dp))
                        CompactChip(label = { Text("Try again") }, onClick = { scope.launch { loadMore() } })
                    }
                }
                total < 0 -> item { CircularProgressIndicator(Modifier.size(28.dp), indicatorColor = Accent) }
                items.isEmpty() -> item { Text("Nothing here yet", fontSize = 14.sp) }
            }
            itemsIndexed(items) { _, entry ->
                val icon = when {
                    entry.id.startsWith("shuffle:") -> Icons.Filled.Shuffle
                    entry.id.startsWith("album:") -> Icons.Filled.Album
                    entry.id.startsWith("artist:") -> Icons.Filled.Person
                    entry.id.startsWith("playlist:") || entry.id.startsWith("smart:") || entry.id == "tab:playlists" -> Icons.AutoMirrored.Filled.QueueMusic
                    entry.id.startsWith("tab:") -> Icons.Filled.LibraryMusic
                    else -> Icons.Filled.MusicNote
                }
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = if (entry.subtitle.isNotBlank()) {
                        { Text(entry.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    } else null,
                    icon = { Icon(icon, null, tint = if (entry.id.startsWith("shuffle:")) Accent else Color.White) },
                    colors = if (entry.id.startsWith("shuffle:")) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (entry.browsable) onOpen(entry)
                        else scope.launch {
                            runCatching { link.play(entry.id) }
                            onPlayed()
                        }
                    },
                )
            }
            if (loading && items.isNotEmpty()) item { CircularProgressIndicator(Modifier.size(24.dp), indicatorColor = Accent) }
        }
    }
}
