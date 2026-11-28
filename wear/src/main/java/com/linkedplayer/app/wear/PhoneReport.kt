package com.linkedplayer.app.wear

import android.content.Context
import androidx.media3.common.Player
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Lets the phone show and control what the watch is playing. The watch sends its state when it
 * changes (`/linked/watchstate` message); the phone sends controls as requests
 * (`/linked-watch/control`, answered with the new state by [WatchListener]).
 */
object PhoneReport {
    /** What the watch player is doing, as JSON. Main thread (reads the player). */
    fun state(context: Context, player: Player?): JSONObject {
        val item = player?.currentMediaItem
        if (player == null || item == null) return JSONObject().put("has", false)
        val id = item.mediaId.toLongOrNull()
        val queue = JSONArray()
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex
        // The current song, then up to 200 after it (the phone shows the titles from its library).
        for (i in index until minOf(count, index + 201)) player.getMediaItemAt(i).mediaId.toLongOrNull()?.let { queue.put(it) }
        return JSONObject()
            .put("has", true)
            .put("id", id ?: 0L)
            .put("t", item.mediaMetadata.title?.toString().orEmpty())
            .put("a", item.mediaMetadata.artist?.toString().orEmpty())
            .put("playing", player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING))
            .put("pos", player.currentPosition.coerceAtLeast(0))
            .put("dur", player.duration.coerceAtLeast(0))
            .put("at", System.currentTimeMillis())
            .put("fav", id != null && id in WatchLibrary.snapshot(context).favorites)
            .put("index", index)
            .put("queue", queue)
    }

    /** Sends [state] to the phone, if it's connected. Fire and forget. */
    fun push(context: Context, state: JSONObject) {
        val app = context.applicationContext
        val bytes = state.toString().toByteArray()
        thread(name = "watch-state") { PhoneNode.message(app, com.linkedplayer.shared.WearPaths.WATCH_STATE, bytes) }
    }

    /** Does [action] on the watch player (main thread): toggle, next, prev, fav, jump:<queue index>. */
    fun control(context: Context, player: Player?, action: String) {
        val p = player ?: return
        when {
            action == "toggle" -> if (p.isPlaying) p.pause() else { if (p.playbackState == Player.STATE_IDLE) p.prepare(); p.play() }
            action == "next" -> p.seekToNext()
            action == "prev" -> p.seekToPrevious()
            action == "fav" -> p.currentMediaItem?.mediaId?.toLongOrNull()?.let { id ->
                WatchLibrary.setFavorite(context, id, id !in WatchLibrary.snapshot(context).favorites)
            }
            action.startsWith("jump:") -> action.removePrefix("jump:").toIntOrNull()?.let { offset ->
                // Offsets count from the current song, as in the queue the phone was sent.
                val target = p.currentMediaItemIndex + offset
                if (target in 0 until p.mediaItemCount) { p.seekToDefaultPosition(target); p.play() }
            }
        }
    }
}
