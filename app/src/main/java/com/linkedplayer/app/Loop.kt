package com.linkedplayer.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A–B loop: repeats part of one song. Set from Now Playing; the player service does the
 * looping, so it keeps going with the screen off. Cleared when the song changes.
 */
object ABLoop {
    var mediaId by mutableStateOf<String?>(null)
    var startMs by mutableStateOf<Long?>(null)
    var endMs by mutableStateOf<Long?>(null)

    val active: Boolean get() = startMs != null && endMs != null

    fun clear() {
        mediaId = null
        startMs = null
        endMs = null
    }
}
