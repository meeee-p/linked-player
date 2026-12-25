package com.linkedplayer.app.player

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.shared.LinkedStart

/** Sleep timer, set from Now Playing and run by the player service (so it works with the screen off). */
object SleepTimer {
    /** When to stop, in [SystemClock.elapsedRealtime] milliseconds. */
    var endAt by mutableStateOf<Long?>(null)
        private set
    /** Stop when the current song ends. */
    var endOfSong by mutableStateOf(false)
        private set
    /** Stop when this linked group ends (its song ids, in order). */
    var endOfGroup by mutableStateOf<List<Long>?>(null)
        private set

    val active: Boolean get() = endAt != null || endOfSong || endOfGroup != null

    fun startMinutes(minutes: Int) {
        endOfSong = false
        endOfGroup = null
        endAt = SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun startEndOfSong() {
        endAt = null
        endOfGroup = null
        endOfSong = true
    }

    fun startEndOfGroup(songIds: List<Long>) {
        endAt = null
        endOfSong = false
        endOfGroup = songIds
    }

    fun cancel() {
        endAt = null
        endOfSong = false
        endOfGroup = null
    }

    /** Whether the player should pause when [currentId] ends, [nextId] being the next in the queue. */
    fun stopsAfter(currentId: Long?, nextId: Long?): Boolean {
        if (endOfSong) return true
        val group = endOfGroup ?: return false
        // Queue ids can be hidden server copies of phone songs: compare as the library shows them.
        return currentId == null || LinkedStart.stopsAfter(Dedup.canonical(currentId), nextId?.let(Dedup::canonical), group)
    }

    fun remainingMs(): Long? = endAt?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0) }
}
