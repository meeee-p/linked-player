package com.linkedplayer.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The music on this PC: every audio file under the folders chosen in Settings → Library (like the
 * phone's own songs). Tags are read with jaudiotagger; what was read is remembered per file (path,
 * size and date), so a rescan only reads new or changed files. Songs from the app's own downloads
 * folder aren't listed here: they're server songs that were saved (see Downloads).
 */
object LocalMusic {
    private val extensions = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "aif", "aiff", "wma", "ape", "wv", "dsf", "mka", "alac")

    @Serializable
    private data class Cached(val path: String, val size: Long, val modified: Long, val song: Song)

    init {
        // jaudiotagger is chatty; only real problems should show.
        Logger.getLogger("org.jaudiotagger").level = Level.SEVERE
    }

    fun songId(path: String) = "file:$path"

    /** Scans [folders] (skipping [skip], the downloads folder). [progress] gets the count so far. */
    fun scan(folders: List<String>, skip: String?, progress: (Int) -> Unit = {}): List<Song> {
        val cache = (Files.load(ListSerializer(Cached.serializer()), "local_library.json") ?: emptyList()).associateBy { it.path }
        val skipDir = skip?.let { File(it).absolutePath.lowercase() }
        val out = ArrayList<Cached>()
        for (folder in folders) {
            val root = File(folder)
            if (!root.isDirectory) continue
            root.walkTopDown().onEnter { dir -> skipDir == null || !dir.absolutePath.lowercase().startsWith(skipDir) }
                .filter { it.isFile && it.extension.lowercase() in extensions }
                .forEach { f ->
                    val path = f.absolutePath
                    val old = cache[path]
                    val entry = if (old != null && old.size == f.length() && old.modified == f.lastModified()) old
                    else read(f)?.let { Cached(path, f.length(), f.lastModified(), it) }
                    if (entry != null) {
                        out += entry
                        if (out.size % 200 == 0) progress(out.size)
                    }
                }
        }
        Files.save(out, ListSerializer(Cached.serializer()), "local_library.json")
        return out.map { it.song }
    }

    /** What was found last time, for a quick start (the real scan follows in the background). */
    fun cached(): List<Song> = (Files.load(ListSerializer(Cached.serializer()), "local_library.json") ?: emptyList()).map { it.song }

    private fun read(f: File): Song? = runCatching {
        val audio = AudioFileIO.read(f)
        val tag = audio.tag
        val header = audio.audioHeader
        fun t(k: FieldKey) = runCatching { tag?.getFirst(k) }.getOrNull().orEmpty().trim()
        val title = t(FieldKey.TITLE).ifBlank { f.nameWithoutExtension }
        val artist = t(FieldKey.ARTIST).ifBlank { "Unknown artist" }
        val album = t(FieldKey.ALBUM).ifBlank { f.parentFile?.name ?: "Unknown album" }
        var albumArtist = t(FieldKey.ALBUM_ARTIST)
        if (albumArtist == artist) albumArtist = ""
        fun num(s: String) = s.substringBefore('/').trim().toIntOrNull() ?: 0
        Song(
            id = songId(f.absolutePath),
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            albumId = "file-album:" + matchKey(albumArtist.ifBlank { artist }) + "|" + matchKey(album),
            duration = header?.preciseTrackLength ?: header?.trackLength?.toDouble() ?: 0.0,
            track = num(t(FieldKey.TRACK)),
            disc = num(t(FieldKey.DISC_NO)),
            year = t(FieldKey.YEAR).take(4).toIntOrNull() ?: 0,
            genre = t(FieldKey.GENRE),
            created = f.lastModified() / 1000,
            suffix = f.extension.lowercase(),
            bitRate = header?.bitRateAsNumber?.toInt() ?: 0,
            sampleRate = header?.sampleRateAsNumber ?: 0,
            bitDepth = header?.bitsPerSample ?: 0,
            size = f.length(),
            path = f.absolutePath,
        )
    }.getOrElse {
        // Unreadable tags: still list the file by its name.
        Song(
            id = songId(f.absolutePath), title = f.nameWithoutExtension, artist = "Unknown artist",
            album = f.parentFile?.name ?: "Unknown album", albumId = "file-album:" + matchKey(f.parentFile?.name ?: ""),
            created = f.lastModified() / 1000, suffix = f.extension.lowercase(), size = f.length(), path = f.absolutePath,
        )
    }

    /** The cover embedded in a file (or a cover.jpg / folder.jpg next to it). */
    fun artwork(path: String): ByteArray? {
        runCatching { AudioFileIO.read(File(path)).tag?.firstArtwork?.binaryData }.getOrNull()?.let { return it }
        val dir = File(path).parentFile ?: return null
        for (name in listOf("cover.jpg", "folder.jpg", "cover.png", "front.jpg", "Cover.jpg", "Folder.jpg")) {
            val f = File(dir, name)
            if (f.isFile) return runCatching { f.readBytes() }.getOrNull()
        }
        return null
    }
}
