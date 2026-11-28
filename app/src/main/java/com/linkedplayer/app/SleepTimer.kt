package com.linkedplayer.app

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Sleep timer, set from Now Playing and run by the player service (so it works with the screen off). */
object SleepTimer {
    /** When to stop, in [SystemClock.elapsedRealtime] milliseconds. */
    var endAt by mutableStateOf<Long?>(null)
    /** Stop when the current song ends. */
    var endOfSong by mutableStateOf(false)

    val active: Boolean get() = endAt != null || endOfSong

    fun startMinutes(minutes: Int) {
        endOfSong = false
        endAt = SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun startEndOfSong() {
        endAt = null
        endOfSong = true
    }

    fun cancel() {
        endAt = null
        endOfSong = false
    }

    fun remainingMs(): Long? = endAt?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0) }
}
