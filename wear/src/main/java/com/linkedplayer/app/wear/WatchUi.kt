package com.linkedplayer.app.wear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.provider.Settings
import android.text.format.DateUtils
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
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.*
import kotlinx.coroutines.Dispatchers
import com.linkedplayer.shared.songCount
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** The watch's own player, seen from the screens. */
class WatchPlayer(private val context: Context) {
    private val future = MediaController.Builder(
        context, SessionToken(context, ComponentName(context, WatchPlayerService::class.java))
    ).buildAsync()

    val controller: MediaController?
        get() = if (future.isDone) runCatching { future.get() }.getOrNull() else null

    private fun whenReady(block: (MediaController) -> Unit) {
        future.addListener({ runCatching { future.get() }.getOrNull()?.let(block) }, ContextCompat.getMainExecutor(context))
    }

    /** Plays [songs] from [start], in the order given. */
    fun play(songs: List<WSong>, start: Int = 0) {
        if (songs.isEmpty()) return
        whenReady { c ->
            c.setMediaItems(songs.map { MediaItem.Builder().setMediaId(it.id.toString()).build() }, start.coerceIn(0, songs.lastIndex), 0L)
            c.prepare()
            c.play()
        }
    }

    fun release() = MediaController.releaseFuture(future)
}

/** What the watch is playing. */
data class WatchNow(
    val hasSong: Boolean,
    val title: String,
    val artist: String,
    val songId: Long?,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    /** Waiting for Bluetooth headphones. */
    val needsHeadphones: Boolean,
)

@Composable
fun rememberWatchNow(player: WatchPlayer): WatchNow? {
    var now by remember { mutableStateOf<WatchNow?>(null) }
    LaunchedEffect(player) {
        while (true) {
            val c = player.controller
            now = c?.let {
                val item = it.currentMediaItem
                WatchNow(
                    hasSong = item != null,
                    title = item?.mediaMetadata?.title?.toString().orEmpty(),
                    artist = item?.mediaMetadata?.artist?.toString().orEmpty(),
                    songId = item?.mediaId?.toLongOrNull(),
                    playing = it.isPlaying,
                    positionMs = it.currentPosition,
                    durationMs = it.duration.coerceAtLeast(0),
                    needsHeadphones = it.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
                )
            }
            delay(500)
        }
    }
    return now
}

private fun agoText(ms: Long): String =
    if (ms <= 0) "Not synced yet"
    else "Synced " + DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()


/** First screen: what's playing on the watch, its library, the phone remote, and syncing. */
@Composable
fun HomeScreen(player: WatchPlayer, onWatchNow: () -> Unit, onLibrary: () -> Unit, onPhone: () -> Unit) {
    val context = LocalContext.current
    val listState = rememberScalingLazyListState()
    val lib = WatchLibrary.data
    val now = rememberWatchNow(player)
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Linked Player") } }
            if (now?.hasSong == true) {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text("Playing on watch", maxLines = 1) },
                        icon = { Icon(if (now.playing) Icons.Filled.GraphicEq else Icons.Filled.PlayArrow, null) },
                        colors = ChipDefaults.primaryChipColors(),
                        onClick = onWatchNow,
                    )
                }
            }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Library") },
                    secondaryLabel = {
                        Text(
                            if (lib.server != null) "${lib.localCount} copied · ${lib.songs.size - lib.localCount} to stream"
                            else songCount(lib.songs.size),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    },
                    icon = { Icon(Icons.Filled.LibraryMusic, null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    onClick = onLibrary,
                )
            }
            if (lib.songs.isNotEmpty()) {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Shuffle all") },
                        icon = { Icon(Icons.Filled.Shuffle, null, tint = WearAccent) },
                        colors = ChipDefaults.secondaryChipColors(),
                        onClick = {
                            player.play(WatchShuffle.shuffle(lib.songs, lib.groups, lib.smartShuffle))
                            onWatchNow()
                        },
                    )
                }
            }
            if (lib.canStream) {
                item {
                    var on by remember { mutableStateOf(WatchLibrary.streamingOn(context)) }
                    ToggleChip(
                        modifier = Modifier.fillMaxWidth(),
                        checked = on,
                        onCheckedChange = {
                            on = it
                            Thread { WatchLibrary.setStreaming(context, it) }.start()
                        },
                        label = { Text("Stream from server") },
                        secondaryLabel = { Text(if (on) "Whole library" else "Copied songs only", maxLines = 1) },
                        appIcon = { Icon(Icons.Filled.Cloud, null) },
                        toggleControl = { Switch(checked = on) },
                    )
                }
            }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Control phone") },
                    secondaryLabel = { Text("Linked Player on your phone") },
                    icon = { Icon(Icons.Filled.PhoneAndroid, null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    onClick = onPhone,
                )
            }
            item {
                val status = when {
                    SyncState.running && SyncState.total > 0 -> "Copying ${SyncState.done} of ${SyncState.total}…"
                    SyncState.running -> "Asking the phone…"
                    SyncState.message != null -> SyncState.message!!
                    else -> agoText(SyncState.lastSync)
                }
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (SyncState.running) "Syncing" else "Sync now") },
                    secondaryLabel = { Text(status, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    icon = {
                        if (SyncState.running && SyncState.total > 0) {
                            CircularProgressIndicator(
                                progress = SyncState.done.toFloat() / SyncState.total,
                                modifier = Modifier.size(24.dp), indicatorColor = WearAccent, strokeWidth = 3.dp
                            )
                        } else Icon(Icons.Filled.Sync, null)
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    enabled = !SyncState.running,
                    onClick = { SyncService.start(context) },
                )
            }
            if (lib.songs.isEmpty() && !SyncState.running) {
                item {
                    Text(
                        "Choose music on your phone: Linked Player → Settings → Watch. Favorite songs and albums copy automatically; add your Funnel address there to stream everything.",
                        fontSize = 12.sp, textAlign = TextAlign.Center, color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

/** The watch library's sections. */
@Composable
fun WatchLibraryScreen(onOpen: (route: String) -> Unit) {
    val listState = rememberScalingLazyListState()
    val lib = WatchLibrary.data
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Library") } }
            // Favorite Songs is a playlist now (top of Playlists), like on the phones.
            val rows = listOf(
                Triple("lists/playlists", "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
                Triple("lists/albums", "Albums", Icons.Filled.Album),
                Triple("lists/artists", "Artists", Icons.Filled.Person),
                Triple("list/songs/-", "Songs", Icons.Filled.MusicNote),
            )
            items(rows) { (route, label, icon) ->
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(label) },
                    icon = { Icon(icon, null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    onClick = { onOpen(route) },
                )
            }
            if (lib.songs.isEmpty()) {
                item { Text("Nothing copied yet. Sync from the first screen.", fontSize = 13.sp, textAlign = TextAlign.Center) }
            }
        }
    }
}

/** Playlists, albums or artists on the watch. */
@Composable
fun WatchListsScreen(kind: String, onOpen: (route: String) -> Unit) {
    val listState = rememberScalingLazyListState()
    val lib = WatchLibrary.data
    val rows: List<Triple<String, String, String>> = remember(lib, kind) {
        when (kind) {
            "playlists" -> listOf(Triple("list/favorites/-", "★ Favorite Songs", songCount(lib.songsFor(lib.favorites).size))) +
                lib.playlists.mapNotNull { p ->
                    val n = lib.songsFor(p.songIds).size
                    if (n == 0) null else Triple("list/playlist/${p.id}", p.name, songCount(n) + if (p.synced) " · copied" else "")
                }
            "albums" -> lib.albums.map { a -> Triple("list/album/${a.id}", (if (a.id in lib.favoriteAlbums) "★ " else "") + a.title, a.artist) }
            else -> lib.artists.map { (name, songs) -> Triple("list/artist/${android.net.Uri.encode(name)}", name, songCount(songs.size)) }
        }
    }
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text(when (kind) { "playlists" -> "Playlists"; "albums" -> "Albums"; else -> "Artists" }) } }
            if (rows.isEmpty()) item { Text("Nothing here yet", fontSize = 13.sp) }
            items(rows.size) { i ->
                val (route, title, subtitle) = rows[i]
                Column(Modifier.fillMaxWidth()) {
                // Letter headers (A, B, C…) on Artists, like the phones.
                if (kind == "artists") {
                    val letter = indexLetter(title)
                    if (i == 0 || indexLetter(rows[i - 1].second) != letter) LetterLabel(letter)
                }
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ChipDefaults.secondaryChipColors(),
                    onClick = { onOpen(route) },
                )
                }
            }
        }
    }
}

/** The letter a name files under ("The " ignored, accents dropped, digits under #). */
fun indexLetter(name: String): String {
    val c = nameKey(name).firstOrNull { it.isLetterOrDigit() } ?: return "#"
    val base = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD).first().uppercaseChar()
    return if (base in 'A'..'Z') base.toString() else "#"
}

/** A small letter above each run of a list (A, B, C…). */
@Composable
private fun LetterLabel(letter: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(letter, color = WearAccent, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 2.dp))
    }
}

/** A list of songs: Shuffle at the top, then the songs (tap one to play from there). */
@Composable
fun WatchSongsScreen(kind: String, key: String, player: WatchPlayer, onPlayed: () -> Unit) {
    val listState = rememberScalingLazyListState()
    val haptic = LocalHapticFeedback.current
    val lib = WatchLibrary.data
    val context = LocalContext.current
    // Streamed songs already saved on the watch (they play without a connection).
    val saved by produceState(emptySet<String>()) { value = withContext(Dispatchers.IO) { WatchCache.savedSids(context) } }
    val (title, songs, groups) = remember(lib, kind, key) {
        when (kind) {
            "favorites" -> Triple("Favorite Songs", lib.songsFor(lib.favorites), lib.groups)
            "playlist" -> lib.playlists.firstOrNull { it.id == key }.let { p ->
                Triple(p?.name ?: "Playlist", lib.songsFor(p?.songIds.orEmpty()), p?.groups.orEmpty() + lib.groups)
            }
            "album" -> lib.albums.firstOrNull { it.id.toString() == key }.let { a -> Triple(a?.title ?: "Album", a?.songs.orEmpty(), lib.groups) }
            "artist" -> lib.artists.firstOrNull { it.first == key }.let { a -> Triple(key, a?.second.orEmpty(), lib.groups) }
            else -> Triple("Songs", lib.songs.sortedBy { nameKey(it.title) }, lib.groups)
        }
    }
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
            if (songs.isEmpty()) {
                item { Text("Nothing here yet", fontSize = 13.sp) }
            } else {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Shuffle") },
                        icon = { Icon(Icons.Filled.Shuffle, null, tint = WearAccent) },
                        colors = ChipDefaults.primaryChipColors(),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            player.play(WatchShuffle.shuffle(songs, groups, lib.smartShuffle))
                            onPlayed()
                        },
                    )
                }
            }
            items(songs.size) { i ->
                val s = songs[i]
                Column(Modifier.fillMaxWidth()) {
                // Letter headers on Songs (by title), like the phones.
                if (kind == "songs") {
                    val letter = indexLetter(s.title)
                    if (i == 0 || indexLetter(songs[i - 1].title) != letter) LetterLabel(letter)
                }
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(s.artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    // A cloud for songs that stream; a note for songs copied to the watch.
                    // A note: copied to the watch. A filled cloud: streamed and saved on the watch.
                    // An outlined cloud: streams each time (needs a connection).
                    icon = {
                        Icon(
                            when {
                                s.local -> Icons.Filled.MusicNote
                                s.sid != null && s.sid in saved -> Icons.Filled.Cloud
                                else -> Icons.Outlined.Cloud
                            },
                            null
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        // A linked group plays from its first song, as on the phones.
                        val (ids, from) = com.linkedplayer.shared.LinkedStart.arrange(songs.map { it.id }, i, groups)
                        val byId = songs.associateBy { it.id }
                        player.play(ids.mapNotNull { byId[it] }, from)
                        onPlayed()
                    },
                )
                }
            }
        }
    }
}

/** Up Next on the watch: the playing song, then what's coming; tap one to jump to it. */
@Composable
fun WatchQueueScreen(player: WatchPlayer, onJumped: () -> Unit) {
    val listState = rememberScalingLazyListState()
    val haptic = LocalHapticFeedback.current
    // (index in the queue, title, artist), from the playing song on; refreshed each second.
    var rows by remember { mutableStateOf<List<Triple<Int, String, String>>?>(null) }
    LaunchedEffect(player) {
        while (true) {
            rows = player.controller?.let { c ->
                val start = c.currentMediaItemIndex
                (start until minOf(c.mediaItemCount, start + 200)).map { i ->
                    val md = c.getMediaItemAt(i).mediaMetadata
                    Triple(i, md.title?.toString().orEmpty(), md.artist?.toString().orEmpty())
                }
            }
            delay(1000)
        }
    }
    Scaffold(timeText = { TimeText() }, positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Up Next") } }
            // The playing song first, then Shuffle and Repeat, then what's coming (like the phones).
            rows?.firstOrNull()?.let { (_, title, artist) ->
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { Icon(Icons.Filled.GraphicEq, null, tint = WearAccent) },
                        colors = ChipDefaults.primaryChipColors(),
                        onClick = { onJumped() },
                    )
                }
            }
            item {
                var repeat by remember { mutableIntStateOf(player.controller?.repeatMode ?: Player.REPEAT_MODE_OFF) }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    // Shuffle: what's after the playing song, keeping linked songs together.
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            player.controller?.let { c -> shuffleRest(c, WatchLibrary.data) }
                        },
                        colors = ButtonDefaults.secondaryButtonColors(),
                        modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
                    ) { Icon(Icons.Filled.Shuffle, "Shuffle what's next") }
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            repeat = when (repeat) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }
                            player.controller?.repeatMode = repeat
                        },
                        colors = if (repeat == Player.REPEAT_MODE_OFF) ButtonDefaults.secondaryButtonColors() else ButtonDefaults.primaryButtonColors(backgroundColor = WearAccent),
                        modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
                    ) {
                        Icon(if (repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                            when (repeat) { Player.REPEAT_MODE_ONE -> "Repeat one"; Player.REPEAT_MODE_ALL -> "Repeat all"; else -> "Repeat off" })
                    }
                }
            }
            // Radio from the playing song, when the watch can reach the server.
            val lib = WatchLibrary.data
            val current = player.controller?.currentMediaItem?.mediaId?.toLongOrNull()?.let { lib.byId[it] }
            if (lib.server != null && current?.sid != null) {
                item {
                    val scope = rememberCoroutineScope()
                    var busy by remember { mutableStateOf(false) }
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (busy) "Finding songs…" else "Radio from this song", maxLines = 1) },
                        icon = { Icon(Icons.Filled.Radio, null, tint = WearAccent) },
                        colors = ChipDefaults.secondaryChipColors(),
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                val songs = withContext(Dispatchers.IO) { watchRadio(lib, current) }
                                busy = false
                                if (songs.size > 1) {
                                    player.play(songs)
                                    onJumped()
                                }
                            }
                        },
                    )
                }
            }
            val list = rows?.drop(1)
            item { Text("Continue Playing", fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
            when {
                list == null -> item { CircularProgressIndicator(Modifier.size(28.dp), indicatorColor = WearAccent) }
                list.isEmpty() -> item { Text("Nothing queued", fontSize = 13.sp) }
            }
            items(list.orEmpty().size) { n ->
                val (index, title, artist) = list!![n]
                val playing = false
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(if (playing) "Playing now" else artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { Icon(if (playing) Icons.Filled.GraphicEq else Icons.Filled.MusicNote, null, tint = if (playing) WearAccent else Color.White) },
                    colors = if (playing) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!playing) player.controller?.let { it.seekToDefaultPosition(index); it.play() }
                        onJumped()
                    },
                )
            }
        }
    }
}

/** Shuffles the songs after the playing one, keeping linked songs together and in order. */
private fun shuffleRest(c: androidx.media3.session.MediaController, lib: WatchLibraryData) {
    val from = c.currentMediaItemIndex + 1
    if (from >= c.mediaItemCount) return
    val rest = (from until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull()?.let { id -> lib.byId[id] } }
    val shuffled = WatchShuffle.shuffle(rest, lib.groups, lib.smartShuffle)
    c.removeMediaItems(from, c.mediaItemCount)
    c.addMediaItems(shuffled.map { MediaItem.Builder().setMediaId(it.id.toString()).build() })
}

/** Now Playing for music on the watch: cover behind, progress ring, controls; the crown sets volume. */
@Composable
fun WatchNowPlaying(player: WatchPlayer, onLibrary: () -> Unit, onQueue: () -> Unit = {}) {
    val context = LocalContext.current
    val now = rememberWatchNow(player)
    val haptic = LocalHapticFeedback.current
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var art by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(now?.songId) {
        val id = now?.songId
        art = if (id == null) null else withContext(Dispatchers.IO) {
            val lib = WatchLibrary.snapshot(context)
            val song = lib.byId[id] ?: return@withContext null
            val f = WatchLibrary.artFile(context, song.albumId)
            // Streamed songs: fetch the cover from the server once and keep it.
            val server = lib.server
            if (!f.exists() && server != null && song.coverArt != null) {
                runCatching {
                    val bytes = java.net.URL(server.coverUrl(song.coverArt)).readBytes()
                    if (bytes.isNotEmpty()) f.writeBytes(bytes)
                }
            }
            if (f.exists()) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
        }
    }

    val focus = remember { FocusRequester() }
    var turned by remember { mutableFloatStateOf(0f) }
    var volumeTick by remember { mutableIntStateOf(0) }
    var showVolume by remember { mutableStateOf(false) }
    LaunchedEffect(volumeTick) {
        if (volumeTick > 0) { showVolume = true; delay(1500); showVolume = false }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun control(action: (MediaController) -> Unit) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        player.controller?.let(action)
    }

    Scaffold(timeText = { TimeText() }) {
        Box(
            Modifier.fillMaxSize()
                .onRotaryScrollEvent {
                    turned += it.verticalScrollPixels
                    if (abs(turned) > 48f) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (turned > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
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
                if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.45f)
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.8f)))))

            val n = now
            val progress = if (n != null && n.durationMs > 0) (n.positionMs.toFloat() / n.durationMs).coerceIn(0f, 1f) else 0f
            val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val ring by animateFloatAsState(if (showVolume) volume else progress, label = "ring")
            CircularProgressIndicator(
                progress = ring,
                modifier = Modifier.fillMaxSize().padding(2.dp),
                startAngle = 300f, endAngle = 240f, strokeWidth = 4.dp,
                indicatorColor = if (showVolume) Color.White else WearAccent,
                trackColor = Color.White.copy(alpha = 0.15f),
            )
            AnimatedVisibility(showVolume, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp)) {
                Text("Volume", fontSize = 12.sp, color = Color.White)
            }

            when {
                n == null -> CircularProgressIndicator(Modifier.size(32.dp), indicatorColor = WearAccent)
                !n.hasSong -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Nothing playing", fontSize = 15.sp, color = Color.White)
                    Spacer(Modifier.height(10.dp))
                    Chip(label = { Text("Library") }, icon = { Icon(Icons.Filled.LibraryMusic, null) }, onClick = onLibrary, colors = ChipDefaults.primaryChipColors())
                }
                else -> Column(Modifier.padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(n.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(n.artist, fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { control { it.seekToPrevious() } }, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
                            Icon(Icons.Filled.SkipPrevious, "Previous")
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { control { if (it.isPlaying) it.pause() else it.play() } }, modifier = Modifier.size(ButtonDefaults.LargeButtonSize)) {
                            Icon(if (n.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (n.playing) "Pause" else "Play", Modifier.size(30.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { control { it.seekToNext() } }, colors = ButtonDefaults.secondaryButtonColors(), modifier = Modifier.size(ButtonDefaults.SmallButtonSize)) {
                            Icon(Icons.Filled.SkipNext, "Next")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (n.needsHeadphones) {
                        // Wear OS doesn't play music on the watch speaker.
                        CompactChip(
                            label = { Text("Connect headphones") },
                            icon = { Icon(Icons.Filled.Headphones, null) },
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            },
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Favorite: saved here at once, and on the phone (and Last.fm) when it's in reach.
                            val id = n.songId
                            val fav = id != null && id in WatchLibrary.data.favorites
                            CompactButton(
                                onClick = {
                                    if (id != null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        WatchLibrary.setFavorite(context, id, !fav)
                                    }
                                },
                                colors = ButtonDefaults.secondaryButtonColors(),
                            ) {
                                Icon(
                                    if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                                    if (fav) "Remove from favorites" else "Add to favorites",
                                    tint = if (fav) WearAccent else Color.White
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            CompactButton(onClick = onQueue, colors = ButtonDefaults.secondaryButtonColors()) {
                                Icon(Icons.AutoMirrored.Filled.QueueMusic, "Up Next")
                            }
                            Spacer(Modifier.width(8.dp))
                            CompactButton(onClick = onLibrary, colors = ButtonDefaults.secondaryButtonColors()) {
                                Icon(Icons.Filled.LibraryMusic, "Library")
                            }
                        }
                    }
                }
            }
        }
    }
}
