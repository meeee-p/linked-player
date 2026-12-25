package com.linkedplayer.app.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import com.linkedplayer.app.common.webRequest
import com.linkedplayer.app.common.worked
import com.linkedplayer.app.server.RemoteLibrary
import java.io.File

/** Album art for any song: from the phone's files, or the server's cover art for streamed songs. */
object ArtLoader {
    /** Blocks; call off the main thread. */
    fun load(context: Context, songId: Long, size: Int): Bitmap? = when {
        RemoteLibrary.isRemote(songId) -> loadRemote(context, songId, size)
        Build.VERSION.SDK_INT < 29 -> null
        else -> runCatching { context.contentResolver.loadThumbnail(songUri(songId), Size(size, size), null) }.getOrNull()
    }

    private fun loadRemote(context: Context, songId: Long, size: Int): Bitmap? {
        val art = RemoteLibrary.track(context, songId)?.coverArt ?: return null
        // Covers are kept on the phone so they show offline and don't use data twice.
        val file = File(File(context.cacheDir, "covers").apply { mkdirs() }, "${art.hashCode()}_$size.jpg")
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        val url = RemoteLibrary.coverUrl(context, songId, size) ?: return null
        return runCatching {
            val bytes = webRequest(url, connectMs = 10_000) { if (it.worked) it.inputStream.readBytes() else null } ?: return null
            // Kept only when it's a picture (a server can answer with an error text), and never half-written.
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
                val tmp = File.createTempFile("cover", null, file.parentFile)
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) tmp.delete()
            }
        }.getOrNull()
    }
}
