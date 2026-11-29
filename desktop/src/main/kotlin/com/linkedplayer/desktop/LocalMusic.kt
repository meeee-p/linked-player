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

    /**
     * Scans [folders] (skipping [skip], the downloads folder). First lists the audio files, then
     * reads the new or changed ones several at a time (one per processor core, up to 8), since
     * reading tags is the slow part. [progress] gets (files read, files found).
     */
    fun scan(folders: List<String>, skip: String?, progress: (Int, Int) -> Unit = { _, _ -> }): List<Song> {
        val cache = (Files.load(ListSerializer(Cached.serializer()), "local_library.json") ?: emptyList()).associateBy { it.path }
        val skipDir = skip?.let { File(it).absolutePath.lowercase() }
        val files = ArrayList<File>()
        for (folder in folders) {
            val root = File(folder)
            if (!root.isDirectory) continue
            root.walkTopDown().onEnter { dir -> skipDir == null || !dir.absolutePath.lowercase().startsWith(skipDir) }
                .filter { it.isFile && it.extension.lowercase() in extensions }
                .forEach { files += it; if (files.size % 500 == 0) progress(0, files.size) }
        }
        val total = files.size
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        val results = arrayOfNulls<Cached>(total)
        try {
            files.mapIndexed { i, f ->
                pool.submit {
                    val path = f.absolutePath
                    val old = cache[path]
                    results[i] = if (old != null && old.size == f.length() && old.modified == f.lastModified()) {
                        // Older versions named PC albums without their folder: fix that without reading the file again.
                        if (old.song.albumId.count { it == '|' } >= 2) old
                        else old.copy(song = old.song.copy(albumId = albumIdFor(f, old.song.albumArtist.ifBlank { old.song.artist }, old.song.album)))
                    }
                    else read(f)?.let { Cached(path, f.length(), f.lastModified(), it) }
                    val n = done.incrementAndGet()
                    if (n % 100 == 0 || n == total) progress(n, total)
                }
            }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        val out = results.filterNotNull()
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
            albumId = albumIdFor(f, albumArtist.ifBlank { artist }, album),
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
            album = f.parentFile?.name ?: "Unknown album", albumId = albumIdFor(f, "", f.parentFile?.name ?: ""),
            created = f.lastModified() / 1000, suffix = f.extension.lowercase(), size = f.length(), path = f.absolutePath,
        )
    }

    /**
     * An album on the PC: its name and artist, and the folder it's in (so two different albums
     * with the same name, like a single and the album it's from, stay apart). "CD1" / "Disc 2"
     * folders count as their parent folder.
     */
    private fun albumIdFor(f: File, artist: String, album: String): String {
        var dir = f.parentFile
        if (dir != null && Regex("(?i)^(cd|disc|disk)\\s*\\d+.*").matches(dir.name)) dir = dir.parentFile
        return "file-album:" + matchKey(artist) + "|" + matchKey(album) + "|" + (dir?.absolutePath?.lowercase()?.hashCode() ?: 0)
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
