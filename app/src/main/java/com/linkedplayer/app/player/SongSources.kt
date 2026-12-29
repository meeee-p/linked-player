package com.linkedplayer.app.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import com.linkedplayer.app.library.BetterCopy
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.songUri
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality

/** Where a song's audio comes from: its file on the phone, a download, or the server. */
internal class SongSources(private val context: Context) {
    /** Gives a media item its file or stream address, from the song id. */
    fun resolve(item: MediaItem): MediaItem = resolve(item, saved = true)

    private fun resolve(item: MediaItem, saved: Boolean): MediaItem {
        val id = item.mediaId.toLongOrNull() ?: return item
        // The phone's copy is compressed and the server has it lossless: stream that (BetterCopy).
        BetterCopy.streamIdFor(context, id)?.let { better -> stream(item, better, saved)?.let { return it } }
        // Otherwise always a copy on the phone, if there is one: the song itself, a matching phone song, or a download (works offline).
        val file = if (!RemoteLibrary.isRemote(id)) songUri(id) else Dedup.phoneCopy[id]?.let(::songUri) ?: Downloads.localUri(context, id)
        return if (file != null) item.buildUpon().setUri(file).build() else stream(item, id, saved) ?: item
    }

    /**
     * [item] as a stream of [serverSong] at the right quality, with a cache key that stays the same. [saved]:
     * offline, at the quality it's saved in (streamed on Wi-Fi, and now on mobile data, say).
     */
    private fun stream(item: MediaItem, serverSong: Long, saved: Boolean): MediaItem? {
        val wanted = RemoteLibrary.currentQuality(context)
        val quality = if (saved && Offline.active) StreamCache.savedQuality(context, serverSong, wanted) ?: wanted else wanted
        val uri = RemoteLibrary.streamUri(context, serverSong, quality) ?: return null
        return item.buildUpon().setUri(uri).setCustomCacheKey(RemoteLibrary.cacheKey(serverSong, quality)).build()
    }

    /**
     * Where a song's audio is, for a DLNA device to fetch through the phone (see [LanServer]):
     * the same choice as playing on the phone, with its type. A stream comes from the server, never from the song cache.
     */
    fun forCasting(id: Long): LanServer.Source? {
        val uri = resolve(MediaItem.Builder().setMediaId("$id").build(), saved = false).localConfiguration?.uri ?: return null
        val type = when {
            !uri.isWeb -> runCatching { context.contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("audio") }
                ?: Dlna.mimeForSuffix(uri.lastPathSegment?.substringAfterLast('.', ""))
            RemoteLibrary.currentQuality(context) != StreamQuality.Original -> "audio/mpeg"
            else -> Dlna.mimeForSuffix(RemoteLibrary.track(context, BetterCopy.streamIdFor(context, id) ?: id)?.suffix)
        }
        return LanServer.Source(uri, type)
    }
}

/** Whether this is an address on the web (or your server), not something on the phone. */
internal val Uri.isWeb: Boolean get() = scheme?.lowercase().let { it == "http" || it == "https" }
