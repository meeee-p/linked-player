package com.linkedplayer.app.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.linkedplayer.app.common.longs
import com.linkedplayer.app.common.strings
import com.linkedplayer.app.library.Song
import com.linkedplayer.shared.SavedPlace
import java.util.concurrent.Executor
import org.json.JSONArray

/**
 * The queue, the song in it and where in that song, saved as you listen so playback can pick up
 * where it left off after you stop, the app closes, the phone restarts, or something crashes.
 */
object SavedQueue {
    class State(
        val songIds: List<Long>, val index: Int, val positionMs: Long, val repeatMode: Int,
        val shuffleOn: Boolean, val shuffleOriginal: List<String>,
        /** The places of the songs added by hand. */
        val byHand: Set<Int>,
    )

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("saved_queue", Context.MODE_PRIVATE)

    /** Saves the whole queue (when it changes). [byHand]: the places of the songs added by hand. */
    fun saveQueue(context: Context, songIds: List<Long>, byHand: List<Int>, repeatMode: Int) {
        val (shuffleOn, original) = QueueShuffle.snapshot()
        prefs(context).edit {
            putString("ids", JSONArray(songIds).toString())
            putString("byHand", JSONArray(byHand).toString())
            putInt("repeat", repeatMode)
            putBoolean("shuffle", shuffleOn)
            putString("original", JSONArray(original).toString())
        }
    }

    /** Saves the place in the queue (often, while playing). */
    fun savePlace(context: Context, index: Int, positionMs: Long) = prefs(context).edit { putInt("index", index).putLong("position", positionMs) }

    fun load(context: Context): State? {
        val p = prefs(context)
        fun list(key: String) = runCatching { JSONArray(p.getString(key, "[]")) }.getOrNull()
        val ids = list("ids").longs().ifEmpty { return null }
        return State(ids, p.getInt("index", 0), p.getLong("position", 0L), p.getInt("repeat", 0), p.getBoolean("shuffle", false), list("original").strings(), list("byHand").longs().map { it.toInt() }.toSet())
    }
}

/** Saves [player]'s queue as it changes, and puts the saved one back when the app starts. Main thread, unless said otherwise. */
@OptIn(UnstableApi::class)
internal class QueueKeeper(private val context: Context, private val player: Player, private val song: (Long) -> Song?, private val sources: SongSources) : Player.Listener {
    /** Whether the saved queue has been put back (or there was none), so it isn't overwritten first. */
    private var restored = false
    /** The saved queue is still being looked up. */
    val notBackYet: Boolean get() = !restored
    private var changed = true

    init { player.addListener(this) }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) { changed = true }
    override fun onRepeatModeChanged(repeatMode: Int) { changed = true }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = save()
    // Paused or stopped: remember exactly where.
    override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) save() }

    /** Saves the queue if it changed, and always the current song and position. */
    fun save() {
        if (!restored || player.mediaItemCount == 0) return
        if (changed) {
            changed = false
            val songs = player.items.filter { it.mediaId.toLongOrNull() != null }
            SavedQueue.saveQueue(context, songs.map { it.mediaId.toLong() }, songs.indices.filter { songs[it].byHand }, player.repeatMode)
        }
        SavedQueue.savePlace(context, player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0L))
    }

    /** The saved queue as playable items, with where to start. Blocks: call off the main thread. */
    fun savedItems(): MediaSession.MediaItemsWithStartPosition? = SavedQueue.load(context)?.let(::itemsOf)

    /** The Queue (songs added by hand) of the saved one. Blocks: call off the main thread. */
    fun savedByHand(): List<MediaItem> = runCatching { savedItems() }.getOrNull()?.let { s -> s.mediaItems.drop(s.startIndex + 1).filter { it.byHand } }.orEmpty()

    private fun itemsOf(saved: SavedQueue.State): MediaSession.MediaItemsWithStartPosition? {
        val found = saved.songIds.map(song)
        val items = found.mapIndexedNotNull { i, song -> song?.let { sources.resolve(it.toMediaItem()).byHand(i in saved.byHand) } }.ifEmpty { return null }
        // If songs were deleted, start from the saved song (or the next one still there).
        val spot = SavedPlace.resumeAt(found.map { it != null }, saved.index)
        return MediaSession.MediaItemsWithStartPosition(items, spot.index, if (spot.same) saved.positionMs else 0L)
    }

    /** Puts the last queue back (paused), unless something already started playing. [work] finds its songs. */
    fun restore(work: Executor) = work.execute {
        val saved = SavedQueue.load(context)
        val items = saved?.let { runCatching { itemsOf(it) }.getOrNull() }
        Handler(Looper.getMainLooper()).post {
            if (items != null && player.mediaItemCount == 0) {
                player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
                player.repeatMode = saved.repeatMode
                QueueShuffle.restore(saved.shuffleOn, saved.shuffleOriginal)
                player.playWhenReady = false
                player.prepare()
            }
            restored = true
            changed = true
        }
    }
}
