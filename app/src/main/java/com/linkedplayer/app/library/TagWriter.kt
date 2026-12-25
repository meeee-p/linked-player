package com.linkedplayer.app.library

import android.content.Context
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.logging.Level
import java.util.logging.Logger
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.images.ArtworkFactory
import org.jaudiotagger.tag.reference.PictureTypes

/**
 * Changes to make to a song's tags. A null field is left as it is;
 * an empty string removes that tag (except title, which can't be empty).
 */
data class TagEdit(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: String? = null,
    val track: String? = null,
    val genre: String? = null,
    /** New cover art as JPEG bytes, replacing any existing art. */
    val artwork: ByteArray? = null,
    val artworkWidth: Int = 0,
    val artworkHeight: Int = 0,
)

/**
 * Writes tags into the music file itself, so every app sees the change.
 *
 * Android only lets apps write to a music file through its content address, not its path,
 * so this copies the file to the app's cache, edits the copy, then writes it back.
 * A backup of the original is kept until the write-back finishes, and restored if it fails.
 * Call off the main thread, after Android has given permission to change the file.
 */
object TagWriter {
    val SUPPORTED = setOf("mp3", "m4a", "mp4", "m4b", "aac", "flac", "ogg", "opus", "wma", "wav", "aif", "aiff", "dsf")

    init {
        // The tag library is very chatty; keep it out of the log.
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        // Use the library's Android image handling (desktop Java image classes don't exist on Android).
        TagOptionSingleton.getInstance().setAndroid(true)
    }

    fun write(context: Context, song: Song, edit: TagEdit) {
        val resolver = context.contentResolver
        val ext = extensionOf(context, song)
        if (ext !in SUPPORTED) throw IOException("Editing .$ext files isn't supported")

        val workDir = File(context.cacheDir, "tag-edit").apply { mkdirs() }
        val original = File(workDir, "orig-${song.id}.$ext")
        val edited = File(workDir, "edit-${song.id}.$ext")
        try {
            resolver.openInputStream(song.uri)?.use { input ->
                original.outputStream().use { input.copyTo(it) }
            } ?: throw IOException("Couldn't open the file")
            original.copyTo(edited, overwrite = true)

            val audio = AudioFileIO.read(edited)
            val tag = audio.tagOrCreateAndSetDefault
            fun put(key: FieldKey, value: String?) {
                when {
                    value == null -> Unit
                    value.isBlank() -> tag.deleteField(key)
                    else -> tag.setField(key, value.trim())
                }
            }
            put(FieldKey.TITLE, edit.title?.takeIf { it.isNotBlank() })
            put(FieldKey.ARTIST, edit.artist)
            put(FieldKey.ALBUM, edit.album)
            put(FieldKey.ALBUM_ARTIST, edit.albumArtist)
            put(FieldKey.YEAR, edit.year)
            put(FieldKey.TRACK, edit.track)
            put(FieldKey.GENRE, edit.genre)
            if (edit.artwork != null) {
                val art = ArtworkFactory.getNew()
                art.binaryData = edit.artwork
                art.mimeType = "image/jpeg"
                art.pictureType = PictureTypes.DEFAULT_ID
                art.width = edit.artworkWidth
                art.height = edit.artworkHeight
                tag.deleteArtworkField()
                tag.setField(art)
            }
            audio.commit()

            try {
                writeBack(context, song, edited)
            } catch (e: Exception) {
                // Put the original back so a failed save can't leave a broken file.
                runCatching { writeBack(context, song, original) }
                throw e
            }
        } finally {
            original.delete()
            edited.delete()
        }
    }

    private fun writeBack(context: Context, song: Song, source: File) {
        context.contentResolver.openFileDescriptor(song.uri, "rwt")?.use { pfd ->
            FileOutputStream(pfd.fileDescriptor).use { out ->
                out.channel.truncate(0)
                source.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
        } ?: throw IOException("Couldn't write the file")
    }

    private fun extensionOf(context: Context, song: Song): String {
        val fromPath = song.path?.substringAfterLast('/', "")?.substringAfterLast('.', "")
        if (!fromPath.isNullOrBlank()) return fromPath.lowercase()
        context.contentResolver.query(
            song.uri, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME), null, null, null
        )?.use { c ->
            if (c.moveToFirst()) return (c.getString(0) ?: "").substringAfterLast('.', "").lowercase()
        }
        return ""
    }
}
