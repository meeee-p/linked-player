package com.linkedplayer.app.state

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.ServerSync
import com.linkedplayer.app.server.Subsonic
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.songCount

/** The music server (Server tab): connecting, syncing, streaming quality and the song cache. Part of [AppViewModel], as `vm.server`. */
class ServerState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()

    var address by mutableStateOf<String?>(null)
        private set
    var username by mutableStateOf<String?>(null)
        private set
    var songTotal by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set

    init { readServer() }

    private fun readServer() {
        val server = RemoteLibrary.server(app)
        address = server?.baseUrl
        username = server?.user
        songTotal = RemoteLibrary.songs(app).size
        Offline.serverChanged(app)
    }

    // ---- Connecting and the song list ----

    /** Does [work] with the server, one thing at a time, then loads the library again. [status] shows its answer, or what went wrong. */
    private fun ask(starting: String?, failed: String, work: () -> String) {
        if (busy) return
        busy = true
        if (starting != null) status = starting
        vm.background(work) { result ->
            result.onFailure { DebugLog.warn("server", failed, it) }
            busy = false
            if (starting != null) status = result.getOrElse { it.message ?: "$failed." }
            readServer()
            vm.loadSongs(thenSync = true)
        }
    }

    fun connect(url: String, user: String, password: String) = ask("Connecting…", "Couldn't connect") {
        RemoteLibrary.connect(app, url, user, password)
        ServerSync.reset(app) // a new server or user: the first sync combines both sides
        vm.onMain { status = "Connected. Loading your library…" }
        val n = RemoteLibrary.sync(app)
        DebugLog.info("server", "Connected; $n songs")
        "Connected. $n songs added to your library."
    }

    fun sync(quiet: Boolean = false) {
        if (address == null) return
        ask("Syncing…".takeIf { !quiet }, "Couldn't sync") {
            val started = System.currentTimeMillis()
            val n = RemoteLibrary.sync(app)
            DebugLog.info("server", "Library synced: $n songs in ${(System.currentTimeMillis() - started) / 1000} s")
            "Up to date: ${songCount(n)}."
        }
    }

    fun disconnect() {
        RemoteLibrary.disconnect(app)
        ServerSync.reset(app)
        readServer()
        status = null
        vm.loadSongs()
    }

    // ---- Settings (the player reads the saved ones) ----

    var wifiQuality by Saved(RemoteLibrary.wifiQuality(app)) { RemoteLibrary.setWifiQuality(app, it) }
    var mobileQuality by Saved(RemoteLibrary.mobileQuality(app)) { RemoteLibrary.setMobileQuality(app, it) }
    var preloadCount by Saved(RemoteLibrary.preloadCount(app)) { RemoteLibrary.setPreloadCount(app, it) }
    /** Takes effect the next time the app starts (the player is set up once). */
    var wholeSong by Saved(RemoteLibrary.wholeSong(app)) { RemoteLibrary.setWholeSong(app, it) }
    /** Takes effect the next time the app starts (the cache is opened once). */
    var cacheSizeMb by Saved(RemoteLibrary.cacheSizeMb(app)) { RemoteLibrary.setCacheSizeMb(app, it) }

    // ---- The song cache ----

    var cacheUsedMb by mutableIntStateOf(0)
        private set

    fun refreshCacheUsage() = vm.background({ (StreamCache.usedBytes(app) / (1024 * 1024)).toInt() }) { cacheUsedMb = it.getOrDefault(0) }

    fun clearStreamCache() = vm.background({ StreamCache.clear(app) }) {
        cacheUsedMb = 0
        vm.showSnack("Cache cleared")
    }

    // ---- How the server is doing (Server tab → Server status) ----

    var health by mutableStateOf<Subsonic.Status?>(null)
        private set
    var healthError by mutableStateOf<String?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    fun check() {
        val server = RemoteLibrary.server(app)
        if (checking || server == null) return
        checking = true
        vm.background(server::status) { result ->
            checking = false
            health = result.getOrNull() ?: health
            healthError = result.exceptionOrNull()?.let { it.message ?: "Couldn't reach the server." }
        }
    }

    fun startScan() {
        val server = RemoteLibrary.server(app) ?: return
        vm.background(server::startScan) { result ->
            result.onFailure { vm.showSnack(it.message ?: "Couldn't start a scan.") }.onSuccess {
                vm.showSnack("Scanning the server's music…")
                DebugLog.info("server", "Asked the server to scan")
                vm.onMain(3_000) { check() }
            }
        }
    }
}
