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
import com.linkedplayer.shared.ServerReach
import kotlin.concurrent.thread

/**
 * Offline mode: only songs that can play right now are shown and queued (songs on the phone,
 * downloads, and streamed songs saved whole in the song cache). Turns on by itself when there's
 * no connection or the server can't be reached (checked while the app is open), or by hand from the
 * Server tab (prefs `settings/offline`).
 */
object Offline {
    var manual by mutableStateOf(false)
        private set
    var noNetwork by mutableStateOf(false)
        private set
    /** There's a connection, but the server doesn't answer (it's off, or Tailscale is). */
    var serverAway by mutableStateOf(false)
        private set
    val active: Boolean get() = manual || automatic
    /** On by itself: turning it off by hand wouldn't change anything. */
    val automatic: Boolean get() = noNetwork || serverAway
    /** Why it's on, in a few words. */
    val reason: String get() = when {
        noNetwork -> "No connection"
        serverAway -> "Server not reachable"
        else -> "Offline mode"
    }
    /** Server songs whose whole file is in the song cache. */
    var cachedIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    private var started = false
    private val main = Handler(Looper.getMainLooper())

    // ---- Is the server there? (All on the main thread, but the asking itself.) ----

    private val reach = ServerReach()
    private var asked: Subsonic? = null
    /** Goes up when the checks stop or start over: an answer to an older one doesn't count. */
    private var round = 0
    private var watching = false

    /** Checks the server now and keeps an eye on it, until [stopWatching]. */
    fun watchServer(context: Context) {
        val app = context.applicationContext
        watching = true
        val mine = ++round
        val server = RemoteLibrary.server(app)
        if (server?.key != asked?.key) { reach.reset(); serverAway = false }
        asked = server
        if (server == null) return
        thread {
            val answered = server.answers()
            // The songs that can play are known before the pages ask for them.
            val saved = if (answered) null else savedWhole(app)
            main.post {
                if (mine != round) return@post
                // Without any connection it says nothing about the server.
                if (!noNetwork && reach.checked(answered)) DebugLog.info("network", if (reach.unreachable) "Server can't be reached: offline mode" else "Server reachable again")
                if (saved != null) cachedIds = saved
                serverAway = reach.unreachable
                main.postDelayed({ if (mine == round) watchServer(app) }, reach.nextCheckMs)
            }
        }
    }

    /** Connected to a server, or to another one, or disconnected: look at once. */
    fun serverChanged(context: Context) { if (watching && RemoteLibrary.server(context)?.key != asked?.key) watchServer(context) }

    /** The app is closed. What was found out stays until it's opened again, which checks at once. */
    fun stopWatching() { watching = false; round++ }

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
                    // Another network (left home, say): the server may be gone, or back.
                    if (lastKind.isNotEmpty()) main.post { if (watching) watchServer(app) }
                    lastKind = kind
                    DebugLog.info("network", "On $kind")
                }
            }
            override fun onAvailable(network: Network) { main.post { if (noNetwork) { DebugLog.info("network", "Connected again"); noNetwork = false; if (watching) watchServer(app) } } }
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
            val ids = savedWhole(app)
            main.post { cachedIds = ids }
        }
    }

    private fun savedWhole(app: Context): Set<Long> =
        runCatching { StreamCache.entries(app).filter { it.whole }.map { it.songId }.toSet() }.getOrDefault(emptySet())

    /** Whether [song] can play now (always true when offline mode is off). */
    fun canPlay(song: Song): Boolean =
        !active || !RemoteLibrary.isRemote(song.id) || Downloads.states[song.id] == Downloads.State.Done || song.id in cachedIds

    /** [songs] without the ones that can't play now. */
    fun playable(songs: List<Song>): List<Song> = if (!active) songs else songs.filter { canPlay(it) }
}
