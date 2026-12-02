package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.StandardCopyOption
import java.time.Duration

/**
 * Server songs saved on the PC for listening offline, into Music\Linked Player (or a folder chosen
 * in Settings), named Artist\Album\NN Title.ext. Original keeps the server's file as it is; the MP3
 * choices ask the server to convert. A downloaded song plays from its file. These files are left out
 * of the PC's own songs (they're the server's songs).
 */
object Downloads {
    enum class State { Pending, Done }

    val folder: File get() = File(Prefs.string("downloadFolder") ?: File(System.getProperty("user.home"), "Music${File.separator}Linked Player").path)
    fun changeFolder(path: String) { Prefs.set("downloadFolder", path); App.scanLocal() }

    var quality by mutableStateOf(runCatching { StreamQuality.valueOf(Prefs.string("downloadQuality") ?: "") }.getOrDefault(StreamQuality.Original))
        private set
    fun changeQuality(q: StreamQuality) { quality = q; Prefs.set("downloadQuality", q.name) }

    /** Song id → file. */
    private var files: Map<String, String> = Files.load(MapSerializer(String.serializer(), String.serializer()), "downloads.json") ?: emptyMap()
    val states = mutableStateMapOf<String, State>().apply { files.keys.forEach { put(it, State.Done) } }
    private val gate = Semaphore(3)

    fun fileFor(songId: String): File? = files[songId]?.let(::File)?.takeIf { it.isFile }
    fun isDownloaded(s: Song) = states[s.id] == State.Done

    fun download(songs: List<Song>) {
        val c = App.server ?: run { App.showSnack("Connect your server to download songs."); return }
        val todo = songs.mapNotNull { App.serverSong(it) }.filter { !it.isLocal && states[it.id] == null }
        if (todo.isEmpty()) return
        App.showSnack(if (todo.size == 1) "Downloading ${todo[0].title}" else "Downloading ${todo.size} songs")
        val q = quality
        for (s in todo) {
            states[s.id] = State.Pending
            appScope.launch {
                val ok = gate.withPermit { withContext(Dispatchers.IO) { fetch(c, s, q) } }
                if (ok != null) {
                    files = files + (s.id to ok.absolutePath)
                    states[s.id] = State.Done
                    DebugLog.info("download", "Downloaded \"${s.title}\" (${q.name})")
                    save()
                } else {
                    states.remove(s.id)
                    DebugLog.warn("download", "Download of \"${s.title}\" failed")
                    App.showSnack("Couldn't download ${s.title}")
                }
            }
        }
    }

    fun remove(songs: List<Song>) {
        for (s in songs) {
            val id = App.serverSong(s)?.id ?: s.id
            files[id]?.let { File(it).delete() }
            files = files - id
            states.remove(id)
        }
        save()
    }

    private fun save() = Files.save(files, MapSerializer(String.serializer(), String.serializer()), "downloads.json")

    private fun clean(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().trimEnd('.').ifBlank { "_" }.take(120)

    private suspend fun fetch(c: ServerConfig, s: Song, q: StreamQuality): File? = runCatching {
        val ext = if (q == StreamQuality.Original) s.suffix.ifBlank { "audio" } else "mp3"
        val dir = File(folder, clean(s.libraryArtist) + File.separator + clean(s.album))
        dir.mkdirs()
        val name = (if (s.disc > 1) "${s.disc}-" else "") + (if (s.track > 0) "%02d ".format(s.track) else "") + clean(s.title) + "." + ext
        val target = File(dir, name)
        val url = if (q == StreamQuality.Original) Subsonic.downloadUrl(c, s.id) else Subsonic.streamUrl(c, s.id, q)
        val tmp = File(dir, "$name.part")
        val req = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(10)).GET().build()
        val res = Subsonic.http.sendAsync(req, HttpResponse.BodyHandlers.ofFile(tmp.toPath())).await()
        if (res.statusCode() !in 200..299 || tmp.length() < 1024) { tmp.delete(); return null }
        java.nio.file.Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        target
    }.getOrNull()
}

/** Song radio: songs like this one (from the server, which asks Last.fm), linked groups kept whole. */
object Radio {
    suspend fun start(seed: Song) {
        val c = App.server
        val server = App.serverSong(seed)
        var ids: List<String> = emptyList()
        if (c != null && server != null) ids = runCatching { withContext(Dispatchers.IO) { Subsonic.similarSongs(c, server.id) } }.getOrDefault(emptyList())
        var found = App.songs(ids).filter { it.id != seed.id }
        if (found.size < 5) {
            // Not enough from the server: same artist, then same genre.
            val sameArtist = App.songs.filter { it.id != seed.id && nameKey(it.libraryArtist) == nameKey(seed.libraryArtist) }.shuffled()
            val sameGenre = if (seed.genre.isBlank()) emptyList() else App.songs.filter { it.id != seed.id && it.genre == seed.genre }.shuffled()
            found = (found + sameArtist + sameGenre).distinctBy { it.id }.take(60)
        }
        if (found.isEmpty()) { App.showSnack("No songs like this one were found"); return }
        val withGroups = ArrayList<Song>()
        val seen = HashSet<String>()
        for (s in listOf(seed) + found) for (g in App.withGroup(s)) if (seen.add(g.id)) withGroups += g
        Player.play(withGroups)
        App.showSnack("Radio from ${seed.title}")
    }
}
