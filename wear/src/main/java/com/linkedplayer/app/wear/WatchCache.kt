@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.linkedplayer.app.wear

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.linkedplayer.shared.SwitchingDataSource
import java.io.File

/**
 * Songs streamed on the watch are kept here as they play, so playing them again uses no data and
 * works offline. When it's full, the songs played longest ago make room. The size is chosen on the
 * phone (Settings → Watch, sent with the song list) and applies the next time the player starts.
 */
object WatchCache {
    @Volatile private var cache: SimpleCache? = null

    fun sizeMb(context: Context): Int = context.getSharedPreferences("sync", Context.MODE_PRIVATE).getInt("cacheMb", 500)

    fun setSizeMb(context: Context, mb: Int) {
        context.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putInt("cacheMb", mb).apply()
    }

    fun cache(context: Context): SimpleCache {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            // In files, not the cache folder, so Wear OS doesn't empty it behind our back.
            val dir = File(context.applicationContext.filesDir, "stream-cache")
            val c = SimpleCache(
                dir, LeastRecentlyUsedCacheEvictor(com.linkedplayer.shared.CacheLimit.bytes(sizeMb(context), dir)),
                StandaloneDatabaseProvider(context.applicationContext)
            )
            cache = c
            return c
        }
    }

    /** Same song = same cache entry, even though the login part of the address changes. */
    fun keyFor(sid: String) = "watch:$sid"

    /** Server ids of the songs that are fully saved in the cache. Off the main thread. */
    fun savedSids(context: Context): Set<String> {
        val c = runCatching { cache(context) }.getOrNull() ?: return emptySet()
        return c.keys.mapNotNull { key ->
            if (!key.startsWith("watch:")) return@mapNotNull null
            val length = runCatching { ContentMetadata.getContentLength(c.getContentMetadata(key)) }.getOrDefault(-1L)
            if (length <= 0) return@mapNotNull null
            val cached = runCatching { c.getCachedBytes(key, 0, length) }.getOrDefault(0L)
            if (cached >= length) key.removePrefix("watch:") else null
        }.toSet()
    }

    fun usedBytes(context: Context): Long = runCatching { cache(context).cacheSpace }.getOrDefault(0L)

    fun clear(context: Context) {
        val c = runCatching { cache(context) }.getOrNull() ?: return
        for (key in c.keys.toList()) runCatching { c.removeResource(key) }
    }

    /** Songs on the watch are read straight from their files; streams go through the cache. */
    fun dataSourceFactory(context: Context): DataSource.Factory {
        val local = DefaultDataSource.Factory(context.applicationContext)
        val remote = CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(
                DefaultHttpDataSource.Factory()
                    .setUserAgent("LinkedWatch/1.0 (Wear OS)")
                    .setConnectTimeoutMs(15_000)
                    .setReadTimeoutMs(30_000)
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory { SwitchingDataSource(local.createDataSource(), remote.createDataSource()) }
    }
}
