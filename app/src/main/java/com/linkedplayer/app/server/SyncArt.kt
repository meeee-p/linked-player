package com.linkedplayer.app.server

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.PlaylistArt
import com.linkedplayer.app.ui.parts.prepareArt
import java.io.File

/**
 * Playlist images in the sync data: a smaller copy (600 px JPEG, base64) so the document stays
 * small. The copy made for a given image version is kept, so the same image gives the same text
 * on every sync (and isn't re-encoded each time).
 */
object SyncArt {
    private fun dir(context: Context) = File(context.filesDir, "sync-art")
    private fun cached(context: Context, id: String, version: Long) = File(dir(context), "$id-$version.txt")

    fun forSync(context: Context, p: Playlist): String? {
        if (p.artVersion == 0L) return null
        val file = PlaylistArt.file(context, p.id)
        if (!file.exists()) return null
        val cache = cached(context, p.id, p.artVersion)
        if (cache.exists()) return cache.readText()
        val bytes = prepareArt(file.readBytes(), maxSide = 600)?.jpeg ?: return null
        val text = Base64.encodeToString(bytes, Base64.NO_WRAP)
        dir(context).mkdirs()
        dir(context).listFiles()?.filter { it.name.startsWith(p.id + "-") }?.forEach { it.delete() }
        cache.writeText(text)
        return text
    }

    /** Saves an image that came from another device. Returns the playlist's new image version (0 = none). */
    fun applyFromSync(context: Context, id: String, art: String?): Long {
        dir(context).listFiles()?.filter { it.name.startsWith("$id-") }?.forEach { it.delete() }
        if (art == null) {
            PlaylistArt.delete(context, id)
            return 0L
        }
        val bytes = runCatching { Base64.decode(art, Base64.NO_WRAP) }.getOrNull()
        if (bytes == null || BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) return 0L
        if (!PlaylistArt.save(context, id, bytes)) return 0L
        val version = System.currentTimeMillis()
        dir(context).mkdirs()
        cached(context, id, version).writeText(art)
        return version
    }
}
