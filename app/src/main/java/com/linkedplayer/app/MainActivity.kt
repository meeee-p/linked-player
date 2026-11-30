package com.linkedplayer.app

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller = mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        enableEdgeToEdge()
        Accent.load(this)
        // The weekly automatic backup, if a folder is set (Settings → Backup).
        Thread { Backup.autoBackupIfDue(applicationContext) }.start()
        setContent {
            AppTheme(vm.themeMode) {
                App(vm = vm, controller = controller.value)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.syncIfStale()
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

    override fun onNewIntent(intent: android.content.Intent) {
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
        intent.action = android.content.Intent.ACTION_MAIN // only once
        c.setMediaItem(androidx.media3.common.MediaItem.Builder().setMediaId("shuffle:smart:fav").build())
        c.prepare()
        c.play()
    }

    override fun onStop() {
        // Going to the background: send what changed (plays, favorites…) to the server now.
        vm.syncWithServer()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller.value = null
        super.onStop()
    }
}

/** Puts [songs] right after the current song, or plays them if nothing is queued. */
fun MediaController.playNext(songs: List<Song>) {
    if (songs.isEmpty()) return
    if (mediaItemCount == 0) return playList(songs)
    addMediaItems(currentMediaItemIndex + 1, songs.map { it.toMediaItem() })
}

/** Adds [songs] to the end of the queue, or plays them if nothing is queued. */
fun MediaController.addToQueue(songs: List<Song>) {
    if (songs.isEmpty()) return
    if (mediaItemCount == 0) return playList(songs)
    addMediaItems(songs.map { it.toMediaItem() })
}

/** Plays [list] starting at [start], in the exact order given. */
fun MediaController.playList(list: List<Song>, start: Int = 0) {
    if (list.isEmpty()) return
    shuffleModeEnabled = false
    QueueShuffle.reset()
    setMediaItems(list.map { it.toMediaItem() }, start.coerceIn(0, list.lastIndex), 0L)
    prepare()
    play()
}
