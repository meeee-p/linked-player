package com.linkedplayer.app.stats

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray

/**
 * Every song you've played, in order (repeats included), like Apple Music's History.
 * A song is added once it has played for 10 seconds. Keeps the last 500.
 */
object PlayHistory {
    class Entry(val songId: Long, val at: Long)

    /** Oldest first. */
    var entries by mutableStateOf<List<Entry>>(emptyList())
        private set
    /**
     * The entry for the song playing right now. Up Next hides it (that song is shown as Now
     * Playing), and it joins the visible history once the next song starts.
     */
    var current by mutableStateOf<Entry?>(null)
        private set
    private var loaded = false
    private const val MAX = 500

    /** When History was last cleared (ms), so server sync keeps it cleared on the other devices too. */
    var clearedAt = 0L
        private set

    /** Called (main thread) when History is cleared, so it can be synced. */
    var onCleared: (() -> Unit)? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        clearedAt = prefs(context).getLong("clearedAt", 0L)
        val arr = runCatching { JSONArray(prefs(context).getString("entries", "[]")) }.getOrElse { JSONArray() }
        entries = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONArray(i)?.let { Entry(it.optLong(0), it.optLong(1)) }
        }
    }

    /** Call on the main thread. */
    fun add(context: Context, songId: Long) {
        load(context)
        val entry = Entry(songId, System.currentTimeMillis())
        entries = (entries + entry).takeLast(MAX)
        current = entry
        save(context)
    }

    /** A song played elsewhere (on the watch) at [atMs]: slotted in by time, not as the playing song. */
    fun addPlayed(context: Context, songId: Long, atMs: Long) {
        load(context)
        entries = (entries + Entry(songId, atMs)).sortedBy { it.at }.takeLast(MAX)
        save(context)
    }

    /** The current song stopped being current (another song started, or playback ended). */
    fun leaveCurrent() {
        current = null
    }

    fun clear(context: Context) {
        load(context)
        entries = emptyList()
        current = null
        clearedAt = System.currentTimeMillis()
        prefs(context).edit { putLong("clearedAt", clearedAt) }
        save(context)
        onCleared?.invoke()
    }

    /** History as merged by server sync (this and the other devices). Main thread. */
    fun replaceFromSync(context: Context, synced: List<Entry>, syncedClearedAt: Long) {
        load(context)
        // The playing song's entry may be newer than the sync; keep it as is.
        val playing = current
        entries = (synced + listOfNotNull(playing?.takeIf { p -> synced.none { it.songId == p.songId && it.at == p.at } }))
            .sortedBy { it.at }.takeLast(MAX)
        if (playing != null) current = entries.firstOrNull { it.songId == playing.songId && it.at == playing.at }
        if (syncedClearedAt > clearedAt) {
            clearedAt = syncedClearedAt
            prefs(context).edit { putLong("clearedAt", clearedAt) }
        }
        save(context)
    }

    private fun save(context: Context) {
        val arr = JSONArray()
        entries.forEach { arr.put(JSONArray().put(it.songId).put(it.at)) }
        prefs(context).edit { putString("entries", arr.toString()) }
    }
}
