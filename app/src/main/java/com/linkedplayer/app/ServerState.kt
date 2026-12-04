package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * The music server (Server tab): connecting, syncing, streaming quality and the song cache.
 * Part of [AppViewModel] (as `vm.server`), split out to keep that file manageable.
 */
class ServerState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val main = Handler(Looper.getMainLooper())

    var address by mutableStateOf(RemoteLibrary.config(app)?.baseUrl)
        private set
    var username by mutableStateOf(RemoteLibrary.config(app)?.user)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var songTotal by mutableIntStateOf(RemoteLibrary.songs(app).size)
        private set
    var wifiQuality by mutableStateOf(RemoteLibrary.wifiQuality(app))
        private set
    var mobileQuality by mutableStateOf(RemoteLibrary.mobileQuality(app))
        private set
    var preloadCount by mutableIntStateOf(RemoteLibrary.preloadCount(app))
        private set
    var wholeSong by mutableStateOf(RemoteLibrary.wholeSong(app))
        private set
    var cacheSizeMb by mutableIntStateOf(RemoteLibrary.cacheSizeMb(app))
        private set
    var cacheUsedMb by mutableIntStateOf(0)
        private set

    fun connect(url: String, user: String, password: String) {
        if (busy) return
        busy = true
        status = "Connecting…"
        val ctx = app
        thread {
            val msg = try {
                RemoteLibrary.connect(ctx, url, user, password)
                main.post { status = "Connected. Loading your library…" }
                val n = RemoteLibrary.sync(ctx)
                com.linkedplayer.shared.DebugLog.info("server", "Connected; $n songs")
                "Connected. $n songs added to your library."
            } catch (e: Exception) {
                com.linkedplayer.shared.DebugLog.warn("server", "Couldn't connect", e)
                e.message ?: "Couldn't connect."
            }
            main.post {
                busy = false
                status = msg
                address = RemoteLibrary.config(ctx)?.baseUrl
                username = RemoteLibrary.config(ctx)?.user
                songTotal = RemoteLibrary.songs(ctx).size
                ServerSync.reset(ctx) // a new server or user: the first sync combines both sides
                vm.loadSongs(thenSync = true)
            }
        }
    }

    fun sync(quiet: Boolean = false) {
        if (busy || address == null) return
        busy = true
        if (!quiet) status = "Syncing…"
        val ctx = app
        thread {
            val msg = try {
                val t0 = System.currentTimeMillis()
                val n = RemoteLibrary.sync(ctx)
                com.linkedplayer.shared.DebugLog.info("server", "Library synced: $n songs in ${(System.currentTimeMillis() - t0) / 1000} s")
                "Up to date: ${songCount(n)}."
            } catch (e: Exception) {
                com.linkedplayer.shared.DebugLog.warn("server", "Library sync failed", e)
                e.message ?: "Couldn't sync."
            }
            main.post {
                busy = false
                if (!quiet) status = msg
                songTotal = RemoteLibrary.songs(ctx).size
                vm.loadSongs(thenSync = true)
            }
        }
    }

    fun disconnect() {
        val ctx = app
        RemoteLibrary.disconnect(ctx)
        ServerSync.reset(ctx)
        address = null
        username = null
        songTotal = 0
        status = null
        vm.loadSongs()
    }

    fun changeWifiQuality(q: StreamQuality) {
        wifiQuality = q
        RemoteLibrary.setWifiQuality(app, q)
    }

    fun changeMobileQuality(q: StreamQuality) {
        mobileQuality = q
        RemoteLibrary.setMobileQuality(app, q)
    }

    fun changePreloadCount(n: Int) {
        preloadCount = n
        RemoteLibrary.setPreloadCount(app, n)
    }

    /** Takes effect the next time the app starts (the player is set up once). */
    fun changeWholeSong(on: Boolean) {
        wholeSong = on
        RemoteLibrary.setWholeSong(app, on)
    }

    /** Takes effect the next time the app starts (the cache is opened once). */
    fun changeCacheSize(mb: Int) {
        cacheSizeMb = mb
        RemoteLibrary.setCacheSizeMb(app, mb)
    }

    fun refreshCacheUsage() {
        val ctx = app
        thread {
            val mb = (StreamCache.usedBytes(ctx) / (1024 * 1024)).toInt()
            main.post { cacheUsedMb = mb }
        }
    }

    fun clearStreamCache() {
        val ctx = app
        thread {
            StreamCache.clear(ctx)
            main.post {
                cacheUsedMb = 0
                vm.showSnack("Cache cleared")
            }
        }
    }

    // ---- Server status ----

    var serverStatus by mutableStateOf<RemoteLibrary.Status?>(null)
        private set
    var serverStatusError by mutableStateOf<String?>(null)
        private set
    var checkingStatus by mutableStateOf(false)
        private set

    /** Asks the server how it's doing (Server tab → Server status). */
    fun refreshStatus() {
        if (checkingStatus || address == null) return
        checkingStatus = true
        val ctx = app
        thread {
            val result = runCatching { RemoteLibrary.status(ctx) }
            main.post {
                checkingStatus = false
                serverStatus = result.getOrNull() ?: serverStatus
                serverStatusError = result.exceptionOrNull()?.let { it.message ?: "Couldn't reach the server." }
            }
        }
    }

    fun startScan() {
        val ctx = app
        thread {
            val error = runCatching { RemoteLibrary.startScan(ctx) }.exceptionOrNull()
            main.post {
                if (error != null) vm.showSnack(error.message ?: "Couldn't start a scan.")
                else {
                    vm.showSnack("Scanning the server's music…")
                    com.linkedplayer.shared.DebugLog.info("server", "Asked the server to scan")
                    main.postDelayed({ refreshStatus() }, 3_000)
                }
            }
        }
    }
}
