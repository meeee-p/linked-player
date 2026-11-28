package com.linkedplayer.app.wear

import android.content.Context
import com.linkedplayer.shared.WearPaths
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Favorites and plays from music played on the watch, kept until the phone has them. The phone
 * then saves the favorites (and loves them on Last.fm), counts the plays, adds them to History and
 * scrobbles them with the time they were played (Last.fm accepts plays up to two weeks old).
 *
 * Sent whenever the phone can be reached: right after each change, when a sync starts, and when
 * the app opens. Survives restarts (prefs "outbox").
 */
object Outbox {
    private val lock = Any()
    private val sending = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun prefs(context: Context) = context.getSharedPreferences("outbox", Context.MODE_PRIVATE)

    private fun read(context: Context, key: String): JSONArray =
        runCatching { JSONArray(prefs(context).getString(key, "[]")) }.getOrElse { JSONArray() }

    private fun write(context: Context, key: String, arr: JSONArray) {
        prefs(context).edit().putString(key, arr.toString()).apply()
    }

    /** Favorite changes the phone doesn't have yet, oldest first: song id → favorite? */
    fun pendingFavorites(context: Context): List<Pair<Long, Boolean>> = synchronized(lock) {
        val arr = read(context, "favs")
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> o.getLong("id") to o.getBoolean("on") } }
    }

    fun favorite(context: Context, id: Long, on: Boolean) {
        synchronized(lock) {
            val arr = read(context, "favs")
            arr.put(JSONObject().put("id", id).put("on", on))
            write(context, "favs", arr)
        }
        flushSoon(context)
    }

    /** A song finished playing on the watch (by the Last.fm rule). */
    fun played(context: Context, song: WSong, startedAtSec: Long) {
        synchronized(lock) {
            val arr = read(context, "plays")
            arr.put(
                JSONObject().put("id", song.id).put("t", song.title).put("a", song.artist)
                    .put("al", song.album).put("d", song.durationMs / 1000).put("ts", startedAtSec)
            )
            // Last.fm ignores plays over two weeks old, so a very long time offline keeps the newest.
            while (arr.length() > MAX_PLAYS) arr.remove(0)
            write(context, "plays", arr)
        }
        flushSoon(context)
    }

    /** Plays waiting for the phone (shown on the first screen). */
    fun waitingPlays(context: Context): Int = synchronized(lock) { read(context, "plays").length() }

    fun flushSoon(context: Context) {
        val app = context.applicationContext
        if (sending.get()) return
        thread(name = "outbox") { flush(app) }
    }

    /** Sends everything waiting. Blocking; quietly gives up if the phone isn't there. */
    fun flush(context: Context) {
        if (!sending.compareAndSet(false, true)) return // one sender at a time
        try {
            val node = PhoneNode.id(context) ?: return
            send(context, "favs") { batch -> PhoneNode.request(context, node, WearPaths.WATCH_FAVORITES, batch.toByteArray()) }
            send(context, "plays") { batch -> PhoneNode.request(context, node, WearPaths.WATCH_PLAYS, batch.toByteArray()) }
        } finally {
            sending.set(false)
        }
    }

    /** Sends [key]'s items in batches (messages are limited to about 100 KB); removes what was sent. */
    private fun send(context: Context, key: String, request: (String) -> ByteArray) {
        while (true) {
            val batch = synchronized(lock) {
                val arr = read(context, key)
                JSONArray().also { b -> for (i in 0 until minOf(arr.length(), BATCH)) b.put(arr.get(i)) }
            }
            if (batch.length() == 0) return
            val reply = runCatching { request(batch.toString()) }.getOrNull()
            if (reply == null || String(reply) != "ok") return // phone app too old or unreachable: keep them
            synchronized(lock) {
                val arr = read(context, key)
                val rest = JSONArray()
                for (i in batch.length() until arr.length()) rest.put(arr.get(i))
                write(context, key, rest)
            }
        }
    }

    private const val BATCH = 150
    private const val MAX_PLAYS = 3000
}
