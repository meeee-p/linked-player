@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.linkedplayer.app

import android.app.Application
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.test.core.app.ApplicationProvider
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Not pictures: songs from the song cache with the server gone. The server here guesses the size of a
 * converted song 2.4% too big, as Navidrome does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneTourCache {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val song = ByteArray(1_000_000) { (it * 31 % 251).toByte() }

    /** Reads all of [id] the way the player does. There's no server at this address. */
    private fun read(id: Long, quality: StreamQuality): ByteArray {
        val source = StreamCache.dataSourceFactory(app).createDataSource()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            source.open(DataSpec.Builder().setUri("http://127.0.0.1:9/song".toUri()).setKey(RemoteLibrary.cacheKey(id, quality)).build())
            while (true) { val n = source.read(buffer, 0, buffer.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buffer, 0, n) }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    /** Puts the song from [from] to [bytes] in the cache, as streamed from a server that said it's [claimed] long. */
    private fun save(id: Long, quality: StreamQuality, claimed: Long, bytes: Int, from: Int = 0) {
        val cache = StreamCache.cache(app)
        val key = RemoteLibrary.cacheKey(id, quality)
        val hole = cache.startReadWrite(key, from.toLong(), (bytes - from).toLong())
        CacheDataSink(cache, CacheDataSink.DEFAULT_FRAGMENT_SIZE).run {
            open(DataSpec.Builder().setUri("http://127.0.0.1:9/song").setKey(key).setPosition(from.toLong()).setLength((bytes - from).toLong()).build())
            write(song, from, bytes - from)
            close()
        }
        cache.releaseHoleSpan(hole)
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, claimed) })
    }

    @Test fun offline() {
        save(-1, StreamQuality.High, 1_024_000, song.size)
        save(-2, StreamQuality.Original, 1_000_000, song.size)
        save(-3, StreamQuality.High, 1_024_000, 700_000) // only partly
        save(-4, StreamQuality.High, 1_024_000, 500_000); save(-4, StreamQuality.High, 1_024_000, song.size, from = 505_000) // a small gap
        assertEquals(setOf(-1L, -2L), StreamCache.entries(app).filter { it.whole }.map { it.songId }.toSet())
        assertEquals(StreamQuality.High, StreamCache.savedQuality(app, -1, StreamQuality.Original))
        assertEquals(null, StreamCache.savedQuality(app, -3, StreamQuality.High))

        // Without offline mode the end that doesn't exist is asked for, and there's no server.
        assertTrue(runCatching { read(-1, StreamQuality.High) }.isFailure)

        Offline.changeManual(app, true)
        // Each plays to its real end and ends there, without the server.
        assertArrayEquals(song, read(-1, StreamQuality.High))
        assertArrayEquals(song, read(-2, StreamQuality.Original))
        assertEquals("the real size is known now", 1f, StreamCache.cachedFraction(app, -1)!!, 0f)
        assertTrue(runCatching { read(-3, StreamQuality.High) }.isFailure)
        assertTrue("a gap isn't the end", runCatching { read(-4, StreamQuality.High) }.isFailure)
        assertTrue(StreamCache.cachedFraction(app, -4)!! < 1f)

        Offline.changeManual(app, false)
        assertArrayEquals(song, read(-1, StreamQuality.High)) // and still plays once it's back online
        assertFalse(Offline.active)
    }
}
