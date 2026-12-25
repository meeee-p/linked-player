package com.linkedplayer.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.common.formatTime

/**
 * A–B loop: repeats part of one song. Set from Now Playing; the player service does the
 * looping, so it keeps going with the screen off. Cleared when the song changes.
 */
object ABLoop {
    var mediaId by mutableStateOf<String?>(null)
        private set
    var startMs by mutableStateOf<Long?>(null)
        private set
    var endMs by mutableStateOf<Long?>(null)
        private set

    val active: Boolean get() = startMs != null && endMs != null

    /** Whether song [id] has a loop, or at least its start. */
    fun isSet(id: String?): Boolean = startMs != null && mediaId == id

    /**
     * The loop button, at [position] of song [id]: first it marks the start, then the end (and goes back
     * to the start with [seekTo]), then it turns the loop off. Returns what to tell.
     */
    fun tap(id: String?, position: Long, seekTo: (Long) -> Unit): String {
        val start = startMs
        return when {
            start == null || mediaId != id -> {
                mediaId = id
                startMs = position
                endMs = null
                "Loop starts at ${formatTime(position)}. Choose \"End loop here\" to set the end."
            }
            endMs != null -> { clear(); "Loop off" }
            position <= start + 1000 -> "Let it play a little past the start, then try again"
            else -> {
                endMs = position
                seekTo(start)
                "Looping ${formatTime(start)} – ${formatTime(position)}"
            }
        }
    }

    fun clear() {
        mediaId = null
        startMs = null
        endMs = null
    }
}
