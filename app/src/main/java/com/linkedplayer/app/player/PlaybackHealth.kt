package com.linkedplayer.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What went wrong while playing the current song, for tracking down glitches (shown in Now
 * Playing's audio quality details). Counted by the playback service, reset for each song.
 * Main thread only.
 */
object PlaybackHealth {
    /** The song these counts belong to. */
    var mediaId by mutableStateOf<String?>(null)
        private set
    /** The phone couldn't hand audio to the speaker in time (a crackle or tiny gap). */
    var dropouts by mutableIntStateOf(0)
        private set
    /** Playback paused to wait for more of the song to arrive. */
    var waits by mutableIntStateOf(0)
        private set
    /** Trouble reaching the server (retried automatically). */
    var connectionErrors by mutableIntStateOf(0)
        private set

    fun reset(id: String?) {
        mediaId = id
        dropouts = 0
        waits = 0
        connectionErrors = 0
    }

    fun dropout() { dropouts++ }
    fun waited() { waits++ }
    fun connectionError() { connectionErrors++ }
}
