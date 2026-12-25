package com.linkedplayer.app.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.shared.DebugLog
import kotlin.concurrent.thread

/**
 * Offline mode: only songs that can play right now are shown and queued (songs on the phone,
 * downloads, and streamed songs saved whole in the song cache). Turns on by itself when there's
 * no connection, or by hand from the Server tab (prefs `settings/offline`).
 */
object Offline {
    var manual by mutableStateOf(false)
        private set
    var noNetwork by mutableStateOf(false)
        private set
    val active: Boolean get() = manual || noNetwork
    /** Server songs whose whole file is in the song cache. */
    var cachedIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    private var started = false
    private val main = Handler(Looper.getMainLooper())

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        manual = app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("offline", false)
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        noNetwork = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var lastKind = ""
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val kind = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                    else -> "other"
                }
                if (kind != lastKind) {
                    lastKind = kind
                    DebugLog.info("network", "On $kind")
                }
            }
            override fun onAvailable(network: Network) { main.post { if (noNetwork) DebugLog.info("network", "Connected again"); noNetwork = false } }
            override fun onLost(network: Network) {
                main.post {
                    noNetwork = cm.activeNetwork == null
                    if (noNetwork) { DebugLog.info("network", "No connection: offline mode"); refreshCache(app) }
                }
            }
        })
        if (active) refreshCache(app)
    }

    fun changeManual(context: Context, on: Boolean) {
        manual = on
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putBoolean("offline", on) }
        if (on) refreshCache(context)
    }

    /** Re-reads which streamed songs are saved whole (in the background). */
    fun refreshCache(context: Context) {
        val app = context.applicationContext
        thread {
            val ids = runCatching {
                StreamCache.entries(app).filter { (it.fraction ?: 0f) >= 0.99f }.map { it.songId }.toSet()
            }.getOrDefault(emptySet())
            main.post { cachedIds = ids }
        }
    }

    /** Whether [song] can play now (always true when offline mode is off). */
    fun canPlay(song: Song): Boolean =
        !active || !RemoteLibrary.isRemote(song.id) || Downloads.states[song.id] == Downloads.State.Done || song.id in cachedIds

    /** [songs] without the ones that can't play now. */
    fun playable(songs: List<Song>): List<Song> = if (!active) songs else songs.filter { canPlay(it) }
}
