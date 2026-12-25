@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.linkedplayer.app.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import com.linkedplayer.app.common.USER_AGENT
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality
import com.linkedplayer.shared.CacheLimit
import com.linkedplayer.shared.SwitchingDataSource
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Streaming support: a song cache on the phone, a data source that uses it for streamed songs
 * (local files are read directly), a deep buffer, and a background loader that fetches the next
 * few songs in the queue before they're needed.
 */
object StreamCache {
    @Volatile
    private var cache: SimpleCache? = null

    fun cache(context: Context): SimpleCache {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val dir = File(context.applicationContext.cacheDir, "stream-cache")
            val maxBytes = CacheLimit.bytes(RemoteLibrary.cacheSizeMb(context), dir)
            val c = SimpleCache(dir, LeastRecentlyUsedCacheEvictor(maxBytes), StandaloneDatabaseProvider(context.applicationContext))
            cache = c
            return c
        }
    }

    /**
     * How much of a streamed song is saved on the phone, 0–1 (at any quality it was streamed in),
     * or null when nothing of it is (or its size isn't known yet). Safe to call off the main thread.
     */
    fun cachedFraction(context: Context, songId: Long): Float? {
        val c = runCatching { cache(context) }.getOrNull() ?: return null
        var best: Float? = null
        for (q in StreamQuality.entries) {
            val key = RemoteLibrary.cacheKey(songId, q)
            val length = runCatching { ContentMetadata.getContentLength(c.getContentMetadata(key)) }.getOrDefault(-1L)
            if (length <= 0) continue
            val cached = runCatching { c.getCachedBytes(key, 0, length) }.getOrDefault(0L)
            val f = (cached.toFloat() / length).coerceIn(0f, 1f)
            if (best == null || f > best) best = f
        }
        return best
    }

    /** A streamed song saved in the cache (all the qualities it was streamed at, together). */
    class Entry(val songId: Long, val bytes: Long, val fraction: Float?, val lastUsed: Long, val qualities: List<StreamQuality>)

    /** Every song in the cache, most recently played first. Blocking: call off the main thread. */
    fun entries(context: Context): List<Entry> {
        val c = runCatching { cache(context) }.getOrNull() ?: return emptyList()
        class Part(val quality: StreamQuality, val bytes: Long, val fraction: Float?, val lastUsed: Long)
        val bySong = HashMap<Long, MutableList<Part>>()
        for (key in c.keys.toList()) {
            // Keys look like "server:-12345@Original" (see RemoteLibrary.cacheKey).
            val m = Regex("^server:(-?\\d+)@(\\w+)$").find(key) ?: continue
            val id = m.groupValues[1].toLongOrNull() ?: continue
            val quality = StreamQuality.entries.firstOrNull { it.name == m.groupValues[2] } ?: continue
            val spans = runCatching { c.getCachedSpans(key) }.getOrNull() ?: continue
            val cached = spans.filter { it.isCached }
            val bytes = cached.sumOf { it.length }
            if (bytes <= 0) continue
            val length = runCatching { ContentMetadata.getContentLength(c.getContentMetadata(key)) }.getOrDefault(-1L)
            val fraction = if (length > 0) (bytes.toFloat() / length).coerceIn(0f, 1f) else null
            bySong.getOrPut(id) { ArrayList() }.add(Part(quality, bytes, fraction, cached.maxOf { it.lastTouchTimestamp }))
        }
        return bySong.map { (id, parts) ->
            Entry(
                songId = id,
                bytes = parts.sumOf { it.bytes },
                fraction = parts.mapNotNull { it.fraction }.maxOrNull(),
                lastUsed = parts.maxOf { it.lastUsed },
                qualities = parts.map { it.quality },
            )
        }.sortedByDescending { it.lastUsed }
    }

    /** Removes one song (at every quality) from the cache. */
    fun remove(context: Context, songId: Long) {
        val c = runCatching { cache(context) }.getOrNull() ?: return
        for (q in StreamQuality.entries) runCatching { c.removeResource(RemoteLibrary.cacheKey(songId, q)) }
    }

    /** Space the cache uses now, in bytes. */
    fun usedBytes(context: Context): Long = runCatching { cache(context).cacheSpace }.getOrDefault(0L)

    fun clear(context: Context) {
        val c = cache(context)
        for (key in c.keys.toList()) runCatching { c.removeResource(key) }
    }

    private fun httpFactory() = DefaultHttpDataSource.Factory()
        .setUserAgent(USER_AGENT)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(30_000)
        .setAllowCrossProtocolRedirects(true)

    /** Reads streamed songs through the cache (filling it as it plays). */
    fun cachedFactory(context: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(cache(context))
        .setUpstreamDataSourceFactory(httpFactory())
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Phone files go straight to the file; web addresses go through the cache. */
    fun dataSourceFactory(context: Context): DataSource.Factory {
        val local = DefaultDataSource.Factory(context.applicationContext)
        val remote = cachedFactory(context)
        return DataSource.Factory { SwitchingDataSource(local.createDataSource(), remote.createDataSource()) }
    }

    /**
     * How far ahead the player loads. It starts playing after 1.5 s of music, and goes on after 3 s if
     * the connection hiccups. Normally it fills up to 5 minutes ahead, then waits until
     * only 1 minute is left before loading more. With [wholeSong] it keeps going until the song
     * (and then the next ones) is fully loaded, up to 30 minutes ahead; the memory cap (96 MB of
     * loaded audio) still applies either way, so a very long hi-res song may stop short of the end.
     */
    fun loadControl(wholeSong: Boolean): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(60_000, if (wholeSong) 30 * 60_000 else 300_000, 1_500, 3_000)
        .setTargetBufferBytes(96 * 1024 * 1024)
        // Whole songs: stop at the memory cap rather than at a time limit.
        .setPrioritizeTimeOverSizeThresholds(!wholeSong)
        .build()
}

/** Loads the next few streamed songs of the queue into the cache, one at a time, so they start instantly. */
class Preloader(private val context: Context, private val player: Player) : Player.Listener {
    private val worker = Executors.newSingleThreadExecutor()
    private val running = AtomicReference<CacheWriter?>(null)
    /** Goes up when the queue or the song changes: what was being loaded for the old one stops. */
    @Volatile private var turn = 0

    init { player.addListener(this) }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = load()
    override fun onTimelineChanged(timeline: Timeline, reason: Int) = load()
    override fun onRepeatModeChanged(repeatMode: Int) = load()

    private fun load() {
        val count = player.mediaItemCount
        val ahead = RemoteLibrary.preloadCount(context)
        if (count == 0 || ahead <= 0) return
        val current = player.currentMediaItemIndex
        val next = (current + 1..current + ahead)
            .mapNotNull { if (it < count) it else if (player.repeatMode == Player.REPEAT_MODE_ALL) it % count else null }
            .takeWhile { it != current }
            .mapNotNull { player.getMediaItemAt(it).localConfiguration }.filter { it.uri.isWeb }
            .map { DataSpec.Builder().setUri(it.uri).setKey(it.customCacheKey).build() }
        val mine = stop()
        if (next.isNotEmpty()) worker.execute {
            for (song in next) {
                if (turn != mine) return@execute
                try {
                    val writer = CacheWriter(StreamCache.cachedFactory(context).createDataSource(), song, null, null)
                    running.set(writer)
                    writer.cache()
                } catch (_: Exception) {
                    // Cancelled, offline or a server hiccup: playback will fetch it normally.
                } finally {
                    running.set(null)
                }
            }
        }
    }

    private fun stop(): Int {
        val next = ++turn
        running.getAndSet(null)?.cancel()
        return next
    }

    fun release() {
        stop()
        worker.shutdownNow()
    }
}
