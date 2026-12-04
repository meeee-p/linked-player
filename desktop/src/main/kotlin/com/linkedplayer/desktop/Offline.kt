package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Offline mode, as on the Android phone: only songs that can play right now are shown and queued
 * (songs in the PC's folders and downloads). On by hand (Server page), or by itself while the
 * server can't be reached (checked every minute, and right away after a failed song).
 */
object Offline {
    var manual by mutableStateOf(Prefs.bool("offline", false))
        private set
    var unreachable by mutableStateOf(false)
        private set
    val active: Boolean get() = manual || unreachable

    fun changeManual(on: Boolean) {
        manual = on
        Prefs.set("offline", on)
        DebugLog.info("network", "Offline mode " + if (on) "on" else "off")
    }

    fun start() {
        appScope.launch {
            while (true) {
                check()
                delay(if (unreachable) 20_000 else 60_000)
            }
        }
    }

    /** Pings the server; two misses in a row (or one while already offline) count as unreachable. */
    private var misses = 0
    suspend fun check() {
        val c = App.server ?: run { unreachable = false; misses = 0; return }
        val ok = runCatching { Subsonic.call(c, "ping") }.isSuccess
        misses = if (ok) 0 else misses + 1
        val now = misses >= 2 || (unreachable && misses >= 1)
        if (now != unreachable) {
            unreachable = now
            DebugLog.info("network", if (now) "Server can't be reached: offline mode" else "Server reachable again")
        }
    }

    /** Whether [s] can play now (always true when offline mode is off). */
    fun canPlay(s: Song): Boolean = !active || s.isLocal || Downloads.isDownloaded(s)

    fun playable(songs: List<Song>): List<Song> = if (!active) songs else songs.filter(::canPlay)
}
