package com.linkedplayer.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What the watch is playing on its own (its Linked Player app with headphones), so the phone can show
 * and control it. The watch sends its state when it changes (`/linked/watchstate`, handled by
 * [WearBridge]); controls go to the watch as `/linked-watch/control` requests.
 */
object WatchRemote {
    class State(
        val hasSong: Boolean,
        val songId: Long,
        val title: String,
        val artist: String,
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        /** When the watch sent this (for working out the position since). */
        val at: Long,
        val favorite: Boolean,
        /** The playing song, then what's next. */
        val queue: List<Long>,
    ) {
        fun positionNow(now: Long = System.currentTimeMillis()): Long {
            val p = positionMs + if (playing) now - at else 0L
            return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
        }
    }

    private val main = Handler(Looper.getMainLooper())

    var state by mutableStateOf<State?>(null)
        private set

    /** Show the "Playing on your watch" bar: playing now, or paused within the last 15 minutes. */
    val showBar: Boolean
        get() = state?.let { it.hasSong && (it.playing || System.currentTimeMillis() - it.at < 15 * 60_000L) } == true

    private fun parse(json: String): State? = runCatching {
        val o = JSONObject(json)
        val q = o.optJSONArray("queue")
        State(
            hasSong = o.optBoolean("has"),
            songId = o.optLong("id"),
            title = o.optString("t"),
            artist = o.optString("a"),
            playing = o.optBoolean("playing"),
            positionMs = o.optLong("pos"),
            durationMs = o.optLong("dur"),
            at = o.optLong("at").takeIf { it > 0 } ?: System.currentTimeMillis(),
            favorite = o.optBoolean("fav"),
            queue = (0 until (q?.length() ?: 0)).map { q!!.getLong(it) },
        )
    }.getOrNull()

    /** A state message from the watch (any thread). */
    fun onMessage(json: String) {
        val s = parse(json) ?: return
        main.post { state = s }
    }

    /** Asks the watch what it's playing (when the app opens). */
    fun refresh(context: Context) = request(context, com.linkedplayer.shared.WearPaths.WATCH_GET_STATE, "")

    /** toggle, next, prev, fav, or jump:<n> (n songs after the playing one). */
    fun control(context: Context, action: String) {
        // Show play/pause straight away; the watch's answer replaces it.
        if (action == "toggle") state?.let { s ->
            state = State(s.hasSong, s.songId, s.title, s.artist, !s.playing, s.positionNow(), s.durationMs, System.currentTimeMillis(), s.favorite, s.queue)
        }
        request(context, com.linkedplayer.shared.WearPaths.WATCH_CONTROL, action)
    }

    private fun request(context: Context, path: String, arg: String) {
        val app = context.applicationContext
        thread(name = "watch-remote") {
            val reply = WearNodes.request(app, path, arg.toByteArray()) ?: return@thread
            parse(String(reply))?.let { s -> main.post { state = s } }
        }
    }
}
