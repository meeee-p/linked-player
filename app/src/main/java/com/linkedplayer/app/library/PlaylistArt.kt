package com.linkedplayer.app.library

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

/** Custom playlist images: one JPEG per playlist in the app's own files (they survive cache clears). */
object PlaylistArt {
    private fun dir(context: Context) = File(context.filesDir, "playlist-art")

    fun file(context: Context, id: String) = File(dir(context), "$id.jpg")

    fun save(context: Context, id: String, jpeg: ByteArray): Boolean = runCatching {
        dir(context).mkdirs()
        val tmp = File(dir(context), "$id.tmp")
        tmp.writeBytes(jpeg)
        val target = file(context, id)
        target.delete()
        tmp.renameTo(target)
    }.getOrDefault(false)

    fun delete(context: Context, id: String) {
        file(context, id).delete()
    }

    /** Deletes images whose playlist no longer exists. */
    fun removeUnused(context: Context, keepIds: Set<String>) {
        dir(context).listFiles()?.forEach { f ->
            if (f.nameWithoutExtension !in keepIds) f.delete()
        }
    }

    /** Decoded images by "id:version", so lists don't decode the same file again and again. */
    private val cache = object : LruCache<String, ImageBitmap>(24) {}

    fun load(context: Context, playlist: Playlist, sizePx: Int): ImageBitmap? {
        val key = "${playlist.id}:${playlist.artVersion}:${if (sizePx > 300) "big" else "small"}"
        cache.get(key)?.let { return it }
        val f = file(context, playlist.id)
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap() ?: return null
        cache.put(key, bmp)
        return bmp
    }
}
