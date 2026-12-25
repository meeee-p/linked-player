package com.linkedplayer.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.linkedplayer.app.library.ArtLoader
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves album art to Android Auto (and the system media controls), which can't read the phone's
 * music library or the server directly. Art is cached as small JPEGs on first request.
 */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        val id = uri.lastPathSegment?.toLongOrNull() ?: throw FileNotFoundException(uri.toString())
        val dir = File(ctx.cacheDir, "auto-art").apply { mkdirs() }
        val file = File(dir, "$id.jpg")
        if (!file.exists() || file.length() == 0L) {
            val art = ArtLoader.load(ctx, id, 512) ?: throw FileNotFoundException("No art for $id")
            val tmp = File(dir, "$id.tmp")
            tmp.outputStream().use { art.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            tmp.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        private const val AUTHORITY = BuildConfig.APPLICATION_ID + ".art"

        fun uri(songId: Long): Uri = Uri.parse("content://$AUTHORITY/song/$songId")

        /** Drops cached art, e.g. after album art is changed in the app. */
        fun clear(context: Context) {
            File(context.cacheDir, "auto-art").listFiles()?.forEach { it.delete() }
        }
    }
}
