package com.linkedplayer.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The queue, the song in it and where in that song, saved as you listen so playback can pick up
 * where it left off after you stop, the app closes, the phone restarts, or something crashes.
 */
object SavedQueue {
    class State(
        val songIds: List<Long>,
        val index: Int,
        val positionMs: Long,
        val repeatMode: Int,
        val shuffleOn: Boolean,
        val shuffleOriginal: List<String>,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("saved_queue", Context.MODE_PRIVATE)

    /** Saves the whole queue (when it changes). */
    fun saveQueue(context: Context, songIds: List<Long>, index: Int, positionMs: Long, repeatMode: Int) {
        val (shuffleOn, original) = QueueShuffle.snapshot()
        prefs(context).edit()
            .putString("ids", JSONArray(songIds).toString())
            .putInt("index", index)
            .putLong("position", positionMs)
            .putInt("repeat", repeatMode)
            .putBoolean("shuffle", shuffleOn)
            .putString("original", JSONArray(original).toString())
            .apply()
    }

    /** Saves just the place in the queue (often, while playing). */
    fun savePosition(context: Context, index: Int, positionMs: Long) {
        prefs(context).edit().putInt("index", index).putLong("position", positionMs).apply()
    }

    fun load(context: Context): State? {
        val p = prefs(context)
        val ids = runCatching { JSONArray(p.getString("ids", "[]")) }.getOrNull() ?: return null
        if (ids.length() == 0) return null
        val original = runCatching { JSONArray(p.getString("original", "[]")) }.getOrElse { JSONArray() }
        return State(
            songIds = (0 until ids.length()).map { ids.getLong(it) },
            index = p.getInt("index", 0),
            positionMs = p.getLong("position", 0L),
            repeatMode = p.getInt("repeat", 0),
            shuffleOn = p.getBoolean("shuffle", false),
            shuffleOriginal = (0 until original.length()).map { original.getString(it) },
        )
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
