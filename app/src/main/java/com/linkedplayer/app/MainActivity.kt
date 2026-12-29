package com.linkedplayer.app

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.linkedplayer.app.library.Backup
import com.linkedplayer.app.library.LibraryLinks
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.player.QueueShuffle
import com.linkedplayer.app.player.addByHand
import com.linkedplayer.app.player.queuedByHand
import com.linkedplayer.app.player.withQueue
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.ServerSync
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.app.ui.App
import com.linkedplayer.app.ui.parts.Accent
import com.linkedplayer.app.ui.parts.AppTheme
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.LinkedStart

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller = mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        Offline.start(this)
        if (savedInstanceState == null) logStartup()
        enableEdgeToEdge()
        Accent.load(this)
        // The weekly automatic backup, if a folder is set (Settings → Backup).
        Thread { Backup.autoBackupIfDue(applicationContext) }.start()
        setContent {
            AppTheme(vm.settings.theme) {
                App(vm = vm, controller = controller.value)
            }
        }
    }

    /** One line with the settings that matter when something goes wrong. */
    private fun logStartup() {
        val ctx = applicationContext
        val server = RemoteLibrary.server(ctx) != null
        DebugLog.info("app", "Started " + listOf(
            "server " + if (server) "connected" else "not set up",
            "Wi-Fi quality ${RemoteLibrary.wifiQuality(ctx).name}",
            "mobile quality ${RemoteLibrary.mobileQuality(ctx).name}",
            "sync " + if (ServerSync.enabled(ctx)) "on" else "off",
            "offline mode " + if (Offline.manual) "on" else "off",
            "Last.fm " + if (LastFm(ctx).isLoggedIn) "signed in" else "signed out",
        ).joinToString(", "))
    }

    override fun onStart() {
        super.onStart()
        DebugLog.info("app", "Opened")
        Offline.watchServer(this)
        FrameLog.start(this)
        vm.sync.startIfStale()
        vm.lastFm.refreshIfDue()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                controller.value = runCatching { future.get() }.getOrNull()
                handleShortcut()
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcut()
    }

    /**
     * The widget's Shuffle favorites button: plays a linked-aware (smart, if chosen) shuffle of
     * Favorite Songs, built by the playback service like Android Auto's Shuffle items.
     */
    private fun handleShortcut() {
        if (intent?.action != NowPlayingWidget.ACTION_SHUFFLE_FAVORITES) return
        val c = controller.value ?: return
        intent.action = Intent.ACTION_MAIN // only once
        c.setMediaItem(MediaItem.Builder().setMediaId("shuffle:smart:fav").build())
        c.prepare()
        c.play()
    }

    override fun onStop() {
        DebugLog.info("app", "Went to the background")
        FrameLog.stop(this)
        Offline.stopWatching()
        // Going to the background: send what changed (plays, favorites…) to the server now.
        vm.sync.start()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller.value = null
        super.onStop()
    }
}

/** Puts songs at the start of the Queue, or plays them if nothing is playing. */
fun MediaController.playNext(all: List<Song>) {
    val songs = Offline.playable(all)
    if (songs.isEmpty()) return
    if (mediaItemCount == 0) return playList(songs)
    addByHand(songs, next = true)
}

/** Adds songs to the end of the Queue (before the rest of Continue Playing), or plays them if nothing is playing. */
fun MediaController.addToQueue(all: List<Song>) {
    val songs = Offline.playable(all)
    if (songs.isEmpty()) return
    if (mediaItemCount == 0) return playList(songs)
    addByHand(songs, next = false)
}

/**
 * Plays [list] starting at [start], in the order given, except that a linked group always starts
 * from its first song: tapping the 2nd song of a group plays the group from the top ([LinkedStart]).
 * [groups] are the links that count here (a playlist passes its own first); library-wide by default.
 * Songs still in the Queue stay in it: they play after the first song, and the rest of its linked group
 * (in this [playlist] too, whatever [groups] says).
 */
fun MediaController.playList(all: List<Song>, start: Int = 0, groups: List<List<Long>> = LibraryLinks.groups, playlist: Playlist? = null) {
    // Offline, songs that can't play now are left out (starting from the tapped song, or the next one that can).
    val list = Offline.playable(all)
    if (list.isEmpty()) return
    val tapped = all.getOrNull(start)
    @Suppress("NAME_SHADOWING")
    val start = if (list === all || tapped == null) start
        else list.indexOf(tapped).takeIf { it >= 0 } ?: all.drop(start).firstNotNullOfOrNull { s -> list.indexOf(s).takeIf { it >= 0 } } ?: 0
    shuffleModeEnabled = false
    QueueShuffle.reset()
    val byId = list.associateBy { it.id }
    val (ids, from) = LinkedStart.arrange(list.map { it.id }, start.coerceIn(0, list.lastIndex), groups)
    setMediaItems(withQueue(ids.mapNotNull { byId[it]?.toMediaItem() }, from, queuedByHand, playlist?.groups.orEmpty().map { it.songIds } + LibraryLinks.groups), from, 0L)
    prepare()
    play()
}
