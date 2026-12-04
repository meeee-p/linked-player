package com.linkedplayer.app.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import com.linkedplayer.shared.Framing
import com.linkedplayer.shared.WearPaths
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One sync from the phone (see WatchSync on the phone): send waiting favorites and plays, get the
 * song list, remove what's no longer wanted, copy missing songs (straight from the server over
 * Wi-Fi when it can, else from the phone) and their covers. Blocking.
 *
 * Used by [SyncService] (Sync now, with a notification) and [NightlySyncWorker] (overnight while
 * charging, which may be stopped part-way; what's copied so far is kept).
 */
class WatchSyncer(
    private val context: Context,
    /** (what's being copied, how many done, how many in all) */
    private val onProgress: (String, Int, Int) -> Unit = { _, _, _ -> },
    private val isStopped: () -> Boolean = { false },
) {
    /** Thrown when [isStopped] turns true: not an error, the next sync carries on. */
    class Stopped : Exception("Stopped for now")

    private val main = Handler(Looper.getMainLooper())

    fun run() {
        try {
            sync()
        } finally {
            releaseWifi()
        }
    }

    private fun sync() {
        val nodeId = PhoneNode.id(context) ?: throw IllegalStateException("Can't reach your phone. Is Bluetooth on?")

        // Favorites and plays from the watch go first, so the new list already includes them.
        Outbox.flush(context)

        // 1. The list.
        val manifest = java.io.ByteArrayOutputStream()
        receive(nodeId, MANIFEST_PATH, manifest)
        val json = manifest.toString(Charsets.UTF_8.name())
        val wanted = WatchLibrary.parse(json)
        WatchLibrary.saveList(context, json)
        // The stream cache size chosen on the phone (used the next time the player starts).
        runCatching { org.json.JSONObject(json).optInt("cacheMb", -1) }.getOrDefault(-1).takeIf { it >= 0 }?.let { WatchCache.setSizeMb(context, it) } // 0 = no limit

        // 2. Remove songs and covers that aren't wanted any more. A song already here under another
        // file type (copied before as MP3, now copied as it is) is kept, not copied again.
        val wantedById = wanted.songs.associateBy { it.id }
        WatchLibrary.musicDir(context).listFiles()?.forEach { f ->
            if (f.name.endsWith(".part")) { f.delete(); return@forEach }
            val song = f.nameWithoutExtension.toLongOrNull()?.let { wantedById[it] }
            when {
                song == null -> f.delete()
                f.name != "${song.id}.${song.ext}" -> {
                    val target = WatchLibrary.file(context, song)
                    if (target.exists()) f.delete() else f.renameTo(target)
                }
            }
        }
        val keepArt = (wanted.songs + wanted.catalog).map { "${it.albumId}.jpg" }.toSet()
        WatchLibrary.artDir(context).listFiles()?.forEach { f -> if (f.name !in keepArt) f.delete() }
        WatchLibrary.load(context)

        // 3. Copy the missing songs: three at a time from the server (the server converts while
        // the watch downloads), the phone's own files one at a time (Bluetooth is the limit there).
        val server = wanted.server
        if (server != null) wifi = requestWifi()
        val missing = wanted.songs.filter { !WatchLibrary.file(context, it).exists() }
        main.post { SyncState.total = missing.size; SyncState.done = 0 }
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val failedInARow = AtomicInteger(0)
        val lastError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val stopReason = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val phoneLock = Any()
        val pool = Executors.newFixedThreadPool(if (server != null) PARALLEL else 1)
        try {
            val jobs = missing.map { song ->
                pool.submit {
                    if (stopReason.get() != null) return@submit
                    if (isStopped()) { stopReason.set(Stopped()); return@submit }
                    if (WatchLibrary.musicDir(context).usableSpace < MIN_FREE_BYTES) {
                        stopReason.set(IllegalStateException("The watch is nearly full. Remove a playlist on the phone (Settings → Watch)."))
                        return@submit
                    }
                    onProgress("${song.title} · ${song.artist}", done.get(), missing.size)
                    val target = WatchLibrary.file(context, song)
                    val tmp = File(target.parentFile, target.name + ".part")
                    // Straight from the server when it can be reached (much faster than through the
                    // phone over Bluetooth); otherwise the phone sends it.
                    var result = if (server != null && song.sid != null) {
                        runCatching { tmp.outputStream().use { download(if (song.raw) server.rawUrl(song.sid) else server.streamUrl(song.sid), it) } }
                    } else Result.failure(IllegalStateException("No server"))
                    if (result.isFailure) result = synchronized(phoneLock) {
                        runCatching { tmp.outputStream().use { receive(nodeId, FILE_PREFIX + song.id, it) } }
                    }
                    result.exceptionOrNull()?.let {
                        lastError.set(it.message)
                        com.linkedplayer.shared.DebugLog.warn("sync", "Couldn't copy \"${song.title}\": ${it.message}")
                    }
                    if (result.isSuccess && tmp.length() > 0) {
                        tmp.renameTo(target)
                        failedInARow.set(0)
                    } else {
                        tmp.delete()
                        failed.incrementAndGet()
                        if (failedInARow.incrementAndGet() >= 3 * PARALLEL) {
                            stopReason.set(IllegalStateException("Copying stopped: ${lastError.get() ?: "the phone isn't answering"}"))
                        }
                    }
                    val n = done.incrementAndGet()
                    main.post { SyncState.done = n }
                    // Let the library show new songs as they arrive.
                    if (n % 10 == 0) WatchLibrary.load(context)
                }
            }
            jobs.forEach { runCatching { it.get() } }
        } finally {
            pool.shutdownNow()
        }
        stopReason.get()?.let { throw it }

        // 4. Album covers, a few at a time.
        val albums = wanted.songs.groupBy { it.albumId }.filterKeys { !WatchLibrary.artFile(context, it).exists() }
        val coverPool = Executors.newFixedThreadPool(if (server != null) 4 else 1)
        try {
            albums.map { (albumId, songs) ->
                coverPool.submit {
                    if (isStopped()) return@submit
                    val file = WatchLibrary.artFile(context, albumId)
                    val cover = songs.firstNotNullOfOrNull { it.coverArt }
                    if (server != null && cover != null) {
                        val tmp = File(file.path + ".part")
                        val got = runCatching { tmp.outputStream().use { download(server.coverUrl(cover), it) }; tmp.renameTo(file) }
                        if (got.isSuccess && file.exists()) return@submit
                        tmp.delete()
                    }
                    val bytes = synchronized(phoneLock) {
                        runCatching { PhoneNode.request(context, nodeId, WearPaths.ART, songs.first().id.toString().toByteArray()) }.getOrNull()
                    }
                    if (bytes != null && bytes.isNotEmpty()) runCatching { file.writeBytes(bytes) }
                }
            }.forEach { runCatching { it.get() } }
        } finally {
            coverPool.shutdownNow()
        }
        if (isStopped()) throw Stopped()
        val failedCount = failed.get()

        WatchLibrary.load(context)
        val now = System.currentTimeMillis()
        SyncState.prefs(context).edit().putLong("lastSync", now).apply()
        main.post {
            SyncState.lastSync = now
            SyncState.message = if (failedCount > 0) "$failedCount song${if (failedCount == 1) "" else "s"} couldn't be copied. They'll be tried next time." else null
        }
    }

    // ---- Straight from the server ----

    /** Wi-Fi, asked for while syncing: Wear OS otherwise sends data through the phone's Bluetooth. */
    @Volatile private var wifi: android.net.Network? = null
    private var wifiCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private fun requestWifi(): android.net.Network? {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val got = java.util.concurrent.CountDownLatch(1)
        var network: android.net.Network? = null
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: android.net.Network) {
                network = n
                got.countDown()
            }
        }
        val request = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        return try {
            cm.requestNetwork(request, callback)
            wifiCallback = callback
            got.await(10, TimeUnit.SECONDS)
            network
        } catch (e: Exception) {
            null
        }
    }

    private fun releaseWifi() {
        wifiCallback?.let { cb -> runCatching { context.getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        wifiCallback = null
        wifi = null
    }

    /** Downloads [url] into [out] (over Wi-Fi when we have it). Throws unless it's complete. */
    private fun download(url: String, out: OutputStream) {
        val u = java.net.URL(url)
        val conn = ((wifi?.openConnection(u)) ?: u.openConnection()) as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("The server said $code")
            val type = conn.contentType.orEmpty()
            // Subsonic errors come back as XML/JSON with a 200.
            if (type.startsWith("text/") || type.contains("xml") || type.contains("json")) throw IllegalStateException("The server refused (check the address on the phone)")
            conn.inputStream.use { it.copyTo(out, 64 * 1024) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Opens a channel to the phone for [path] and copies the framed data into [out]:
     * blocks of [length][bytes], then 0 for "complete", or -1 and the reason for "failed".
     * Throws with a readable reason unless the transfer is complete.
     */
    private fun receive(nodeId: String, path: String, out: OutputStream) {
        val client = Wearable.getChannelClient(context)
        val channel = try {
            Tasks.await(client.openChannel(nodeId, path), 30, TimeUnit.SECONDS)
        } catch (e: Exception) {
            throw IllegalStateException("Couldn't connect to Linked Player on the phone. Is it updated to 1.51 or newer?")
        }
        try {
            Tasks.await(client.getInputStream(channel), 30, TimeUnit.SECONDS).use { Framing.receive(it, out) }
        } finally {
            runCatching { client.close(channel) }
        }
    }

    companion object {
        private const val MANIFEST_PATH = WearPaths.SYNC_MANIFEST
        private const val FILE_PREFIX = WearPaths.SYNC_FILE_PREFIX
        private const val MIN_FREE_BYTES = 300L * 1024 * 1024
        /** Songs copied from the server at once. */
        private const val PARALLEL = 3
    }
}
