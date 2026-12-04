package com.linkedplayer.desktop

import kotlinx.coroutines.future.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.OffsetDateTime

@Serializable
data class ServerConfig(val url: String, val user: String, val salt: String, val token: String)

class ServerError(message: String) : Exception(message)

// Small helpers for reading the server's JSON.
fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): List<JsonElement> = when (this) { is JsonArray -> this; is JsonObject -> listOf(this); else -> emptyList() }
fun JsonObject?.str(k: String): String = (this?.get(k) as? JsonPrimitive)?.contentOrNull ?: ""
fun JsonObject?.int(k: String): Int = (this?.get(k) as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() } ?: 0
fun JsonObject?.bool(k: String): Boolean = (this?.get(k) as? JsonPrimitive)?.booleanOrNull ?: false

/**
 * The music server (Navidrome or another Subsonic server). The password is never stored:
 * Subsonic accepts md5(password + salt) with the salt. Same requests as the phone apps.
 */
object Subsonic {
    private const val API = "1.16.1"
    private const val CLIENT = "LinkedPlayer"
    /** The hidden playlist holding the sync data (the same name on every device). */
    const val SYNC_PLAYLIST = "Linked Player sync data (don't edit or delete)"

    val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun makeConfig(url: String, user: String, password: String): ServerConfig {
        val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val salt = bytes.joinToString("") { "%02x".format(it) }
        var u = url.trim().trimEnd('/')
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        return ServerConfig(u, user.trim(), salt, md5(password + salt))
    }

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

    private fun query(c: ServerConfig, params: Map<String, String>, multi: List<Pair<String, String>> = emptyList()): String =
        ((mapOf("u" to c.user, "t" to c.token, "s" to c.salt, "v" to API, "c" to CLIENT, "f" to "json") + params).entries.map { it.key to it.value } + multi)
            .joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    fun url(c: ServerConfig, method: String, params: Map<String, String> = emptyMap()): String =
        c.url + "/rest/" + method + "?" + query(c, params)

    /** One API call. With [post], the parameters go in a form body (for long values, like the sync data). */
    suspend fun call(c: ServerConfig, method: String, params: Map<String, String> = emptyMap(), post: Boolean = false, multi: List<Pair<String, String>> = emptyList()): JsonObject {
        if (multi.isNotEmpty()) return callWith(c, method, params, post, multi)
        val req = if (post) {
            HttpRequest.newBuilder(URI(c.url + "/rest/" + method))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "LinkedPlayer/1.0 (Windows)")
                .POST(HttpRequest.BodyPublishers.ofString(query(c, params)))
                .build()
        } else {
            HttpRequest.newBuilder(URI(url(c, method, params)))
                .timeout(Duration.ofSeconds(60))
                .header("User-Agent", "LinkedPlayer/1.0 (Windows)")
                .GET().build()
        }
        val res = try {
            http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).await()
        } catch (e: Exception) {
            throw ServerError("Couldn't reach the server. Check the address and that it's running.")
        }
        if (res.statusCode() !in 200..299) throw ServerError("The server answered with error ${res.statusCode()}. Check the address.")
        val root = runCatching { Files.json.parseToJsonElement(res.body()).jsonObject["subsonic-response"].obj() }.getOrNull()
            ?: throw ServerError("That address isn't a Subsonic music server.")
        if (root.str("status") != "ok") {
            val err = root["error"].obj()
            val code = err.int("code")
            if (code == 40 || code == 41) throw ServerError("Wrong username or password.")
            throw ServerError(err.str("message").ifBlank { "The server returned an error." })
        }
        return root
    }

    // ---------------- Server status ----------------

    data class Status(val software: String, val version: String, val songs: Int, val folders: Int, val lastScan: Long, val scanning: Boolean, val pingMs: Long)

    /** What the server says about itself (Server page → Server Status). */
    suspend fun status(c: ServerConfig): Status {
        val t0 = System.currentTimeMillis()
        val ping = call(c, "ping")
        val pingMs = System.currentTimeMillis() - t0
        val scan = runCatching { call(c, "getScanStatus")["scanStatus"].obj() }.getOrNull()
        val last = scan.str("lastScan").takeIf { it.isNotBlank() }?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
        return Status(
            software = ping.str("type").replaceFirstChar { it.uppercase() }.ifBlank { "Subsonic server" },
            version = ping.str("serverVersion"),
            songs = scan.int("count"), folders = scan.int("folderCount"),
            lastScan = last, scanning = scan.bool("scanning"), pingMs = pingMs,
        )
    }

    /** Asks the server to look for new and changed music (Navidrome: admin users only). */
    suspend fun startScan(c: ServerConfig) {
        try { call(c, "startScan") } catch (e: ServerError) {
            throw ServerError("The server didn't start a scan. On Navidrome only admin users can (${e.message})")
        }
    }

    // ---------------- Library ----------------

    /** Every song on the server (an empty search returns everything on Navidrome). */
    suspend fun allSongs(c: ServerConfig): List<Song> {
        val out = ArrayList<Song>()
        var offset = 0
        while (true) {
            val root = call(c, "search3", mapOf("query" to "", "songCount" to "500", "songOffset" to "$offset", "artistCount" to "0", "albumCount" to "0"))
            val arr = root["searchResult3"].obj()?.get("song").arr()
            arr.mapNotNullTo(out) { song(it.obj()) }
            if (arr.size < 500) break
            offset += 500
        }
        if (out.isEmpty()) {
            // Fallback: walk every album.
            var albumOffset = 0
            while (true) {
                val root = call(c, "getAlbumList2", mapOf("type" to "alphabeticalByName", "size" to "500", "offset" to "$albumOffset"))
                val albums = root["albumList2"].obj()?.get("album").arr()
                for (a in albums) {
                    val id = a.obj().str("id").ifBlank { continue }
                    val album = call(c, "getAlbum", mapOf("id" to id))["album"].obj()
                    album?.get("song").arr().mapNotNullTo(out) { song(it.obj()) }
                }
                if (albums.size < 500) break
                albumOffset += 500
            }
        }
        return out
    }

    private fun song(o: JsonObject?): Song? {
        if (o == null || o.bool("isVideo")) return null
        val id = o.str("id").ifBlank { return null }
        val artist = o.str("artist").ifBlank { "Unknown artist" }
        var albumArtist = o["albumArtists"].arr().firstOrNull().obj().str("name").ifBlank { o.str("displayAlbumArtist") }
        if (albumArtist == artist) albumArtist = ""
        val created = runCatching { OffsetDateTime.parse(o.str("created")).toEpochSecond() }.getOrDefault(0L)
        return Song(
            id = id,
            title = o.str("title").ifBlank { "Unknown title" },
            artist = artist,
            album = o.str("album").ifBlank { "Unknown album" },
            albumArtist = albumArtist,
            albumId = o.str("albumId").ifBlank { "album:" + o.str("album") },
            duration = o.int("duration").toDouble(),
            track = o.int("track"),
            disc = o.int("discNumber"),
            year = o.int("year"),
            genre = o.str("genre"),
            created = created,
            coverArt = o.str("coverArt").ifBlank { null },
            suffix = o.str("suffix"),
            bitRate = o.int("bitRate"),
            sampleRate = o.int("samplingRate"),
            bitDepth = o.int("bitDepth"),
            size = (o["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L,
            serverPath = o.str("path").ifBlank { null },
        )
    }

    fun streamUrl(c: ServerConfig, songId: String, quality: StreamQuality): String =
        if (quality == StreamQuality.Original) url(c, "stream", mapOf("id" to songId, "format" to "raw"))
        else url(c, "stream", mapOf("id" to songId, "maxBitRate" to "${quality.kbps}", "format" to "mp3", "estimateContentLength" to "true"))

    /** The file itself (for downloads): `download` keeps it as it is on the server. */
    fun downloadUrl(c: ServerConfig, songId: String): String = url(c, "download", mapOf("id" to songId))

    fun coverUrl(c: ServerConfig, coverArt: String, size: Int): String = url(c, "getCoverArt", mapOf("id" to coverArt, "size" to "$size"))

    /** Songs like this one (Navidrome asks Last.fm), as server ids. */
    suspend fun similarSongs(c: ServerConfig, songId: String, count: Int = 60): List<String> =
        call(c, "getSimilarSongs", mapOf("id" to songId, "count" to "$count"))["similarSongs"].obj()?.get("song").arr().map { it.obj().str("id") }.filter { it.isNotBlank() }

    // ---------------- Hidden playlists (sync data, the shared Last.fm history) ----------------

    private var renamedOld = false

    /** Hidden playlists from before the rename ("Inorder Player …") get the new name, once. */
    suspend fun renameOldPlaylists(c: ServerConfig) {
        if (renamedOld) return
        val list = runCatching { call(c, "getPlaylists")["playlists"].obj()?.get("playlist").arr() }.getOrNull() ?: return
        val names = list.map { it.obj().str("name") }.toSet()
        for (p in list) {
            val o = p.obj()
            val name = o.str("name")
            if (!name.startsWith("Inorder Player ") || (o.str("owner").ifBlank { c.user }) != c.user) continue
            val renamed = "Linked Player " + name.removePrefix("Inorder Player ")
            if (renamed !in names) runCatching { call(c, "updatePlaylist", mapOf("playlistId" to o.str("id"), "name" to renamed)) }
        }
        renamedOld = true
    }

    /** This user's playlists whose names start with [prefix]: name → id. */
    suspend fun playlistsNamed(c: ServerConfig, prefix: String): Map<String, String> {
        renameOldPlaylists(c)
        val out = LinkedHashMap<String, String>()
        for (p in call(c, "getPlaylists")["playlists"].obj()?.get("playlist").arr()) {
            val o = p.obj()
            val name = o.str("name")
            if (name.startsWith(prefix) && o.str("owner").ifBlank { c.user } == c.user && name !in out) out[name] = o.str("id")
        }
        return out
    }

    suspend fun playlistComment(c: ServerConfig, id: String): String =
        call(c, "getPlaylist", mapOf("id" to id))["playlist"].obj().str("comment")

    /** Saves [text] as a hidden playlist's description, making it (named [name]) if [id] is null. Returns its id. */
    suspend fun writePlaylistComment(c: ServerConfig, id: String?, name: String, text: String): String {
        var pid = id
        if (pid == null) {
            pid = call(c, "createPlaylist", mapOf("name" to name))["playlist"].obj().str("id").ifBlank { null }
                ?: playlistsNamed(c, name)[name]
        }
        pid ?: throw ServerError("The server didn't make the playlist.")
        call(c, "updatePlaylist", mapOf("playlistId" to pid, "comment" to text, "public" to "false"), post = true)
        return pid
    }

    suspend fun deletePlaylist(c: ServerConfig, id: String) { call(c, "deletePlaylist", mapOf("id" to id)) }

    /** A call with repeated parameters (several ids at once), always as a form POST. */
    private suspend fun callWith(c: ServerConfig, method: String, params: Map<String, String>, post: Boolean, multi: List<Pair<String, String>>): JsonObject {
        val req = HttpRequest.newBuilder(URI(c.url + "/rest/" + method))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", "LinkedPlayer/1.0 (Windows)")
            .POST(HttpRequest.BodyPublishers.ofString(query(c, params, multi)))
            .build()
        val res = try { http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).await() } catch (e: Exception) {
            throw ServerError("Couldn't reach the server. Check the address and that it's running.")
        }
        if (res.statusCode() !in 200..299) throw ServerError("The server answered with error ${res.statusCode()}.")
        val root = runCatching { Files.json.parseToJsonElement(res.body()).jsonObject["subsonic-response"].obj() }.getOrNull()
            ?: throw ServerError("That address isn't a Subsonic music server.")
        if (root.str("status") != "ok") throw ServerError(root["error"].obj().str("message").ifBlank { "The server returned an error." })
        return root
    }

    // ---------------- Copy to Navidrome (NavidromeMirror in :core) ----------------

    /** What's starred on the server now: song ids, album ids. */
    suspend fun starred(c: ServerConfig): Pair<Set<String>, Set<String>> {
        val s = call(c, "getStarred2")["starred2"].obj()
        return s?.get("song").arr().map { it.obj().str("id") }.filter { it.isNotEmpty() }.toSet() to
            s?.get("album").arr().map { it.obj().str("id") }.filter { it.isNotEmpty() }.toSet()
    }

    suspend fun ownPlaylists(c: ServerConfig): List<com.linkedplayer.shared.NavidromeMirror.ServerPlaylist> =
        call(c, "getPlaylists")["playlists"].obj()?.get("playlist").arr().map { it.obj() }
            .filter { it.str("owner").ifBlank { c.user } == c.user }
            .map { com.linkedplayer.shared.NavidromeMirror.ServerPlaylist(it.str("id"), it.str("name"), it.str("comment"), it.int("songCount")) }

    suspend fun setStars(c: ServerConfig, songs: List<String>, albums: List<String>, on: Boolean) {
        (songs.map { "id" to it } + albums.map { "albumId" to it }).chunked(100).forEach { call(c, if (on) "star" else "unstar", multi = it) }
    }

    suspend fun writeCopiedPlaylist(c: ServerConfig, w: com.linkedplayer.shared.NavidromeMirror.Write) {
        val songs = w.songs.map { "songId" to it }
        val serverId = w.serverId
        if (serverId != null) {
            callWith(c, "createPlaylist", mapOf("playlistId" to serverId), true, songs)
            return
        }
        val id = callWith(c, "createPlaylist", mapOf("name" to w.name), true, songs)["playlist"].obj().str("id").ifBlank { null }
            ?: throw ServerError("The server didn't make the playlist “${w.name}”.")
        call(c, "updatePlaylist", mapOf("playlistId" to id, "comment" to com.linkedplayer.shared.NavidromeMirror.MARK + w.appId, "public" to "false"), post = true)
    }

    suspend fun renamePlaylist(c: ServerConfig, id: String, name: String) {
        call(c, "updatePlaylist", mapOf("playlistId" to id, "name" to name), post = true)
    }

    /** The sync playlist's id and description, or null if there isn't one yet. */
    suspend fun readSyncData(c: ServerConfig): Pair<String, String>? {
        val id = playlistsNamed(c, SYNC_PLAYLIST)[SYNC_PLAYLIST] ?: return null
        return id to playlistComment(c, id)
    }

    suspend fun writeSyncData(c: ServerConfig, id: String?, text: String): String = writePlaylistComment(c, id, SYNC_PLAYLIST, text)
}
