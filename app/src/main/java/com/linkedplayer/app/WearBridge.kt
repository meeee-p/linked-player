package com.linkedplayer.app

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.linkedplayer.app.library.ArtLoader
import com.linkedplayer.app.library.LibraryStore
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.app.player.AutoLibrary
import com.linkedplayer.app.player.Cast
import com.linkedplayer.app.player.FineVolume
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.app.stats.PlayHistory
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.app.stats.ScrobbleTrack
import com.linkedplayer.app.watch.WatchRemote
import com.linkedplayer.app.watch.WatchSync
import com.linkedplayer.shared.WearPaths
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * Answers the watch remote. Each request is a path under /linked/ with a small payload:
 *
 * - `browse` ({id, offset}) → a page of folders and songs, using the same tree as Android Auto
 * - `play` (item id) → plays it; songs play within their album or playlist, Shuffle items shuffle
 * - `control` (toggle, next, prev, fav, volup, voldown) → done, then the new state
 * - `state` → what's playing, as JSON
 * - `art` (song id) → a small JPEG of the cover
 */
class WearBridge : WearableListenerService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The watch telling us what it's playing on its own (see [WatchRemote]). */
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WearPaths.WATCH_STATE) WatchRemote.onMessage(String(event.data))
    }

    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray> {
        val result = TaskCompletionSource<ByteArray>()
        worker.execute {
            try {
                result.setResult(handle(path.removePrefix("/linked/"), String(request)))
            } catch (e: Exception) {
                result.setException(e)
            }
        }
        return result.task
    }

    /**
     * The watch syncing music to play by itself (see [WatchSync]): it opens a channel for the song
     * list, then one per song file. This runs on the listener's own background thread, so
     * writing a whole file here is fine.
     */
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val client = Wearable.getChannelClient(this)
        val path = channel.path
        try {
            val out = Tasks.await(client.getOutputStream(channel))
            // Closing the stream (not the channel) ends the transfer: closing the channel itself
            // could drop data still on its way, and the watch closes it once it has read it all.
            out.use { o ->
                when {
                    path == WatchSync.MANIFEST_PATH -> WatchSync.writeManifest(applicationContext, o)
                    path.startsWith(WatchSync.FILE_PREFIX) -> {
                        val id = path.removePrefix(WatchSync.FILE_PREFIX).toLongOrNull()
                        if (id != null) WatchSync.writeSong(applicationContext, id, o) else DataOutputStream(o).writeInt(-1)
                    }
                }
            }
        } catch (e: Exception) {
            // The watch went away mid-transfer; it tries again next sync.
            runCatching { client.close(channel) }
        }
    }

    private fun handle(path: String, arg: String): ByteArray = when (path) {
        "browse" -> {
            // {"id": folder, "offset": n} → {"items": [...], "total": n}; a page at a time, since
            // watch messages are limited to about 100 KB.
            val req = runCatching { JSONObject(arg) }.getOrNull()
            val id = req?.optString("id").orEmpty().ifEmpty { AutoLibrary.ROOT }
            val offset = req?.optInt("offset", 0) ?: 0
            if (id == AutoLibrary.ROOT && offset == 0) library.refresh()
            val all = library.children(id).orEmpty()
            val items = all.drop(offset).take(PAGE)
            JSONObject().put("total", all.size).put("items", JSONArray(items.map { item ->
                val m = item.mediaMetadata
                JSONObject()
                    .put("id", item.mediaId)
                    .put("title", m.title?.toString().orEmpty())
                    .put("subtitle", m.subtitle?.toString().orEmpty())
                    .put("browsable", m.isBrowsable == true)
            })).toString().toByteArray()
        }
        "play" -> {
            onPlayer { c ->
                c.setMediaItem(MediaItem.Builder().setMediaId(arg).build())
                c.prepare()
                c.play()
            }
            state()
        }
        "control" -> {
            when (arg) {
                "fav" -> toggleFavorite()
                "volup", "voldown" -> if (Cast.active != null) {
                    // Casting: the crown turns the DLNA device's volume.
                    onPlayer { Cast.adjustVolume(if (arg == "volup") 5 else -5) }
                } else {
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (arg == "volup") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0
                    )
                    FineVolume.set(1f)
                }
                else -> onPlayer { c ->
                    when (arg) {
                        "toggle" -> if (c.isPlaying) c.pause() else { if (c.playbackState == Player.STATE_IDLE) c.prepare(); c.play() }
                        "next" -> c.seekToNext()
                        "prev" -> c.seekToPrevious()
                    }
                }
            }
            state()
        }
        "state" -> state()
        "art" -> {
            val bmp = arg.toLongOrNull()?.let { ArtLoader.load(this, it, 240) }
            if (bmp == null) ByteArray(0) else ByteArrayOutputStream().use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 75, it)
                it.toByteArray()
            }
        }
        // Favorites changed on the watch while playing its own music: [{"id":…,"on":true}, …] in order.
        "watchfav" -> {
            val arr = JSONArray(arg)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                setFavorite(o.getLong("id"), o.getBoolean("on"))
            }
            "ok".toByteArray()
        }
        // Songs played on the watch: [{"id","t","a","al","d" (s),"ts" (start, s)}, …].
        // Counted, added to History and scrobbled, as if played on the phone.
        "watchplays" -> {
            val arr = JSONArray(arg)
            val lastFm = LastFm(this)
            var queued = 0
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getLong("id")
                val started = o.optLong("ts")
                PlayStats.recordPlay(this, id, started, o.optLong("d"))
                main.post { PlayHistory.addPlayed(this, id, started * 1000) }
                val artist = o.optString("a")
                val title = o.optString("t")
                if (lastFm.isLoggedIn && artist.isNotBlank() && artist != UNKNOWN_ARTIST && title.isNotBlank()) {
                    lastFm.queueScrobble(ScrobbleTrack(artist, title, o.optString("al"), o.optLong("d"), started))
                    queued++
                }
            }
            if (queued > 0) thread { runCatching { lastFm.flush() } }
            "ok".toByteArray()
        }
        else -> ByteArray(0)
    }

    private fun state(): ByteArray {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val json = onPlayer { c ->
            val item = c.currentMediaItem
            val id = item?.mediaId?.toLongOrNull()
            JSONObject()
                .put("hasSong", item != null)
                .put("id", item?.mediaId.orEmpty())
                .put("title", item?.mediaMetadata?.title?.toString().orEmpty())
                .put("artist", item?.mediaMetadata?.artist?.toString().orEmpty())
                .put("album", item?.mediaMetadata?.albumTitle?.toString().orEmpty())
                .put("playing", c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING))
                .put("positionMs", c.currentPosition)
                .put("durationMs", c.duration.coerceAtLeast(0))
                .put("favorite", id != null && id in LibraryStore(this).loadFavorites())
        }
        if (Cast.active != null) {
            json.put("volume", Cast.volume.coerceAtLeast(0)).put("maxVolume", 100)
        } else {
            json.put("volume", audio.getStreamVolume(AudioManager.STREAM_MUSIC))
                .put("maxVolume", audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        }
        return json.toString().toByteArray()
    }

    private fun toggleFavorite() {
        val id = onPlayer { it.currentMediaItem?.mediaId?.toLongOrNull() } ?: return
        setFavorite(id, id !in LibraryStore(this).loadFavorites())
    }

    /** Favorites or unfavorites a song (from the watch), and loves it on Last.fm if that's on. */
    private fun setFavorite(id: Long, makeFavorite: Boolean) {
        val store = LibraryStore(this)
        val before = store.loadFavorites()
        if ((id in before) == makeFavorite) return
        store.saveFavorites(if (makeFavorite) listOf(id) + before else before - id)
        main.post { onFavoritesChanged?.invoke() }
        library.song(id)?.let { LastFm.loveIfWanted(this, it, makeFavorite) }
    }

    /**
     * Runs [block] on the main thread with a controller for the player, and waits (on the worker
     * thread) for the answer. Media3 controllers may only be used on the thread they were made on.
     */
    private fun <T> onPlayer(block: (MediaController) -> T): T {
        val result = SettableFuture.create<T>()
        main.post {
            withController(applicationContext) { c, error ->
                if (c == null) {
                    result.setException(error ?: IllegalStateException("No player"))
                    return@withController
                }
                try {
                    result.set(block(c))
                } catch (e: Exception) {
                    result.setException(e)
                }
            }
        }
        return result.get(15, TimeUnit.SECONDS)
    }

    override fun onDestroy() {
        // The controller is shared by the whole app (made with the application context), so it
        // stays connected between watch requests; this short-lived service doesn't own it.
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val PAGE = 60

        // Main thread only.
        private var cachedController: MediaController? = null
        private var pending: ListenableFuture<MediaController>? = null

        /**
         * Gives [then] a connected controller, connecting first if needed. It's built with the
         * application context: a controller built with this service's own context was unbound by
         * Android when the service stopped, and releasing it afterwards crashed the app
         * ("Service not registered").
         */
        private fun withController(app: Context, then: (MediaController?, Exception?) -> Unit) {
            cachedController?.let { c ->
                if (c.isConnected) return then(c, null)
                runCatching { c.release() }
                cachedController = null
            }
            val future = pending ?: MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
                .setApplicationLooper(Looper.getMainLooper())
                .buildAsync()
                .also { pending = it }
            future.addListener({
                if (pending === future) pending = null
                try {
                    val c = future.get()
                    cachedController = c
                    then(c, null)
                } catch (e: Exception) {
                    then(null, e)
                }
            }, { r -> Handler(Looper.getMainLooper()).post(r) })
        }
        private val libraryLock = Any()
        @Volatile private var sharedLibrary: AutoLibrary? = null

        /** Set by the app while it's open, so a favorite from the watch shows up right away. */
        @Volatile var onFavoritesChanged: (() -> Unit)? = null
    }

    private val library: AutoLibrary
        get() = sharedLibrary ?: synchronized(libraryLock) {
            sharedLibrary ?: AutoLibrary(applicationContext).also { sharedLibrary = it }
        }
}
