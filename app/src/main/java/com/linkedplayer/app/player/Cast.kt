package com.linkedplayer.app.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * Playing on a DLNA device (like a HiBy player) instead of the phone: what the screens show, and
 * the requests they make. The playback service does the work (see [SessionPlayer]).
 * Everything here is used on the main thread.
 */
object Cast {
    /** Players found on the Wi-Fi. */
    var devices by mutableStateOf<List<DlnaDevice>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    /** The device playing now, or null for the phone. */
    var active by mutableStateOf<DlnaDevice?>(null)
        internal set
    var connecting by mutableStateOf<DlnaDevice?>(null)
        internal set
    /** Something to tell the user ("Lost connection to …"). */
    var message by mutableStateOf<String?>(null)
        internal set
    /** The device's volume, 0–100, or -1 when it doesn't say. */
    var volume by mutableIntStateOf(-1)
        internal set

    /** Set by the playback service while it runs. */
    internal var player: SessionPlayer? = null

    private val main = Handler(Looper.getMainLooper())

    fun search(context: Context) {
        if (searching) return
        searching = true
        message = null
        val app = context.applicationContext
        thread(name = "dlna-search") {
            runCatching {
                Dlna.discover(app) { d -> main.post { devices = devices.filterNot { it.id == d.id } + d } }
            }
            main.post { searching = false }
        }
    }

    /** Plays on [device], or back on the phone when it's null. */
    fun choose(device: DlnaDevice?) {
        val p = player
        if (p == null) {
            message = "Play something first, then pick where it plays."
            return
        }
        message = null
        p.select(device)
    }

    fun setVolume(value: Int) {
        player?.setRemoteVolume(value)
    }

    fun adjustVolume(delta: Int) {
        if (volume < 0) return
        setVolume((volume + delta).coerceIn(0, 100))
    }
}
