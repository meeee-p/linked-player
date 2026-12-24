package com.linkedplayer.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Streaming quality: Original sends the file as-is; the others ask the server to convert. */
enum class StreamQuality(val label: String, val kbps: Int) {
    Original("Original", 0),
    High("320 kbps", 320),
    Medium("192 kbps", 192),
    Low("128 kbps", 128),
}

/** Server-side details for a streamed song (the rest lives in [Song]). */
data class RemoteTrack(
    val serverId: String,
    val coverArt: String?,
    val suffix: String,
    val bitRate: Int,
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val size: Long,
    /** The server's id for the song's album (the same on every device; used by server sync). */
    val albumServerId: String = "",
    /** Where the file is on the server ("Lossless/Artist/2001 - Album/01 - Song.flac"), to find it again if its id changes. */
    val path: String = "",
    /** ReplayGain (dB) Navidrome read from the file's tags; still applies when the stream is converted and loses them. */
    val trackGain: Double? = null,
    val albumGain: Double? = null,
)

/**
 * Connection to a Subsonic-compatible music server (Navidrome, Gonic, Airsonic, …):
 * settings, library sync, stream and cover URLs. Streamed songs get negative ids so they
 * never clash with songs stored on the phone.
 */
object RemoteLibrary {
    private const val API_VERSION = "1.16.1"
    private const val CLIENT = "LinkedPlayer"

    // ---- Settings ----

    data class Config(val baseUrl: String, val user: String, val salt: String, val token: String)

    @Volatile
    private var config: Config? = null
    @Volatile
    private var tracks: Map<Long, RemoteTrack> = emptyMap()
    @Volatile
    private var songs: List<Song> = emptyList()
    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("server", Context.MODE_PRIVATE)

    fun config(context: Context): Config? {
        load(context)
        return config
    }

    fun isRemote(songId: Long): Boolean = songId < 0

    fun track(context: Context, songId: Long): RemoteTrack? {
        load(context)
        return tracks[songId]
    }

    /** Streamed songs from the last sync (empty if no server is set up). */
    fun songs(context: Context): List<Song> {
        load(context)
        return songs
    }

    fun lastSync(context: Context): Long = prefs(context).getLong("lastSync", 0L)

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        val url = p.getString("url", null)
        config = if (url != null) {
            Config(url, p.getString("user", "") ?: "", p.getString("salt", "") ?: "", p.getString("token", "") ?: "")
        } else null
        readLibrary(context)
    }

    // The password itself is never stored: Subsonic accepts md5(password + salt) with the salt.
    private fun makeConfig(baseUrl: String, user: String, password: String): Config {
        val saltBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val salt = saltBytes.joinToString("") { "%02x".format(it) }
        return Config(normalizeUrl(baseUrl), user.trim(), salt, md5(password + salt))
    }

    private fun normalizeUrl(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        return u
    }

    /** Checks the address and login, then saves them. Blocks. Throws with a readable message. */
    fun connect(context: Context, baseUrl: String, user: String, password: String) {
        val c = makeConfig(baseUrl, user, password)
        call(c, "ping", emptyMap()) // throws if unreachable or wrong login
        // Another server or user: a sync before its songs are here must not name this phone's songs by the old ones.
        if (config(context)?.let { it.baseUrl == c.baseUrl && it.user == c.user } == false) forgetSongs(context)
        prefs(context).edit()
            .putString("url", c.baseUrl).putString("user", c.user)
            .putString("salt", c.salt).putString("token", c.token)
            .apply()
        config = c
        loaded = true
    }

    fun disconnect(context: Context) {
        prefs(context).edit().clear().apply()
        forgetSongs(context)
        config = null
    }

    private fun forgetSongs(context: Context) {
        File(context.filesDir, "server_library.json").delete()
        tracks = emptyMap()
        songs = emptyList()
    }

    // ---- Quality and load-ahead settings ----

    fun wifiQuality(context: Context): StreamQuality =
        StreamQuality.entries.firstOrNull { it.name == prefs(context).getString("wifiQuality", null) } ?: StreamQuality.Original

    fun mobileQuality(context: Context): StreamQuality =
        StreamQuality.entries.firstOrNull { it.name == prefs(context).getString("mobileQuality", null) } ?: StreamQuality.High

    fun setWifiQuality(context: Context, q: StreamQuality) = prefs(context).edit().putString("wifiQuality", q.name).apply()
    fun setMobileQuality(context: Context, q: StreamQuality) = prefs(context).edit().putString("mobileQuality", q.name).apply()

    fun preloadCount(context: Context): Int = prefs(context).getInt("preload", 3)
    fun setPreloadCount(context: Context, n: Int) = prefs(context).edit().putInt("preload", n).apply()

    /** Load the whole playing song while streaming, not a few minutes at a time (see StreamCache.loadControl). */
    fun wholeSong(context: Context): Boolean = prefs(context).getBoolean("wholeSong", true)
    fun setWholeSong(context: Context, on: Boolean) = prefs(context).edit().putBoolean("wholeSong", on).apply()

    fun cacheSizeMb(context: Context): Int = prefs(context).getInt("cacheMb", 1024)
    fun setCacheSizeMb(context: Context, mb: Int) = prefs(context).edit().putInt("cacheMb", mb).apply()

    /** Mobile data (or any metered connection) right now? */
    fun onMeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun currentQuality(context: Context): StreamQuality =
        if (onMeteredNetwork(context)) mobileQuality(context) else wifiQuality(context)

    // ---- URLs ----

    private fun authQuery(c: Config): String =
        "u=" + enc(c.user) + "&t=" + c.token + "&s=" + c.salt + "&v=" + API_VERSION + "&c=" + CLIENT

    /** Stream address for a song at [quality]. */
    fun streamUri(context: Context, songId: Long, quality: StreamQuality): Uri? {
        val c = config(context) ?: return null
        val t = track(context, songId) ?: return null
        var url = c.baseUrl + "/rest/stream?id=" + enc(t.serverId) + "&" + authQuery(c)
        // Converted streams have no file size unless asked to estimate one; without it the
        // player can't tell the song's length or seek in it.
        url += if (quality == StreamQuality.Original) "&format=raw"
        else "&maxBitRate=${quality.kbps}&format=mp3&estimateContentLength=true"
        return Uri.parse(url)
    }

    /** Same song + quality = same cache entry, even though the login part of the URL changes. */
    fun cacheKey(songId: Long, quality: StreamQuality): String = "server:$songId@${quality.name}"

    fun coverUrl(context: Context, songId: Long, size: Int): String? {
        val c = config(context) ?: return null
        val t = track(context, songId) ?: return null
        val art = t.coverArt ?: return null
        return c.baseUrl + "/rest/getCoverArt?id=" + enc(art) + "&size=$size&" + authQuery(c)
    }

    // ---- Server calls ----

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /**
     * One Subsonic API call. With [post], [params] go in a form body instead of the address
     * (OpenSubsonic "formPost"; for values too long for an address, like the sync data).
     */
    private fun call(c: Config, method: String, params: Map<String, String>, post: Boolean = false, multi: List<Pair<String, String>> = emptyList()): JSONObject {
        val query = (params.entries.map { it.key to it.value } + multi).joinToString("") { "&" + enc(it.first) + "=" + enc(it.second) }
        val url = c.baseUrl + "/rest/" + method + "?f=json&" + authQuery(c) + (if (post) "" else query)
        val conn = URL(url).openConnection() as HttpURLConnection
        val text = try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "LinkedPlayer/1.0 (Android)")
            if (post) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(query.removePrefix("&").toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("The server answered with error $code. Check the address.")
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            throw IOException(e.message?.takeIf { it.startsWith("The server") } ?: "Couldn't reach the server. Check the address and that it's running.")
        } finally {
            conn.disconnect()
        }
        val root = try {
            JSONObject(text).getJSONObject("subsonic-response")
        } catch (e: Exception) {
            throw IOException("That address isn't a Subsonic music server.")
        }
        if (root.optString("status") != "ok") {
            val err = root.optJSONObject("error")
            val msg = when (err?.optInt("code")) {
                40, 41 -> "Wrong username or password."
                else -> err?.optString("message") ?: "The server returned an error."
            }
            throw IOException(msg)
        }
        return root
    }

    // ---- Server status (Server tab) ----

    /** What the server says about itself: its software and version, songs and folders, last scan. */
    data class Status(
        val software: String,
        val version: String,
        val apiVersion: String,
        val songs: Int,
        val folders: Int,
        val lastScan: Long,
        val scanning: Boolean,
        val pingMs: Long,
    )

    fun status(context: Context): Status {
        val c = config(context) ?: throw IOException("Not connected.")
        val t0 = System.currentTimeMillis()
        val ping = call(c, "ping", emptyMap())
        val pingMs = System.currentTimeMillis() - t0
        val scan = runCatching { call(c, "getScanStatus", emptyMap()).optJSONObject("scanStatus") }.getOrNull()
        return Status(
            software = ping.optString("type").replaceFirstChar { it.uppercase() }.ifBlank { "Subsonic server" },
            version = ping.optString("serverVersion"),
            apiVersion = ping.optString("version"),
            songs = scan?.optInt("count") ?: 0,
            folders = scan?.optInt("folderCount") ?: 0,
            lastScan = parseDateSec(scan?.optString("lastScan")?.replace(Regex("\\.\\d+"), "")) * 1000,
            scanning = scan?.optBoolean("scanning") ?: false,
            pingMs = pingMs,
        )
    }

    /** Asks the server to look for new and changed music (Navidrome: admin users only). */
    fun startScan(context: Context) {
        val c = config(context) ?: throw IOException("Not connected.")
        try {
            call(c, "startScan", emptyMap())
        } catch (e: IOException) {
            throw IOException("The server didn't start a scan. On Navidrome only admin users can (${e.message})")
        }
    }

    // ---- Sync data (see ServerSync) ----

    /** The hidden playlist that holds the sync data. Its description is the data; it has no songs. */
    const val SYNC_PLAYLIST = "Linked Player sync data (don't edit or delete)"

    /** Hidden playlists from before the app was renamed ("Inorder Player …") get the new name once. */
    private const val OLD_NAME = "Inorder Player "
    private const val NEW_NAME = "Linked Player "
    @Volatile private var renamedOld = false

    private fun renameOldPlaylists(c: Config) {
        if (renamedOld) return
        val list = call(c, "getPlaylists", emptyMap()).optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray()
        val names = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("name") }.toSet()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("name")
            if (!name.startsWith(OLD_NAME) || o.optString("owner", c.user) != c.user) continue
            val renamed = NEW_NAME + name.removePrefix(OLD_NAME)
            if (renamed !in names) runCatching { call(c, "updatePlaylist", mapOf("playlistId" to o.optString("id"), "name" to renamed)) }
        }
        renamedOld = true
    }

    /** The sync playlist's id and description, or null if there isn't one yet. Blocks. */
    fun readSyncData(context: Context): Pair<String, String>? {
        val c = config(context) ?: throw IOException("No server set up.")
        renameOldPlaylists(c)
        val list = call(c, "getPlaylists", emptyMap()).optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray()
        val ids = (0 until list.length()).mapNotNull { i ->
            list.optJSONObject(i)?.takeIf { it.optString("name") == SYNC_PLAYLIST && it.optString("owner", c.user) == c.user }?.optString("id")
        }
        val id = ids.firstOrNull() ?: return null
        // The list may shorten descriptions; ask for the playlist itself.
        val p = call(c, "getPlaylist", mapOf("id" to id)).optJSONObject("playlist") ?: return null
        return id to p.optString("comment")
    }

    /** Saves [text] as the sync playlist's description, making the playlist if [id] is null. Returns its id. Blocks. */
    fun writeSyncData(context: Context, id: String?, text: String): String {
        val c = config(context) ?: throw IOException("No server set up.")
        val playlistId = id ?: call(c, "createPlaylist", mapOf("name" to SYNC_PLAYLIST))
            .optJSONObject("playlist")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: readSyncData(context)?.first
            ?: throw IOException("The server didn't make the sync playlist.")
        call(c, "updatePlaylist", mapOf("playlistId" to playlistId, "comment" to text, "public" to "false"), post = true)
        return playlistId
    }

    /** This user's playlists whose names start with [prefix]: name → id. Blocks. */
    fun playlistsNamed(context: Context, prefix: String): Map<String, String> {
        val c = config(context) ?: throw IOException("No server set up.")
        renameOldPlaylists(c)
        val list = call(c, "getPlaylists", emptyMap()).optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray()
        val out = HashMap<String, String>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = o.optString("name")
            if (name.startsWith(prefix) && o.optString("owner", c.user) == c.user) out.putIfAbsent(name, o.optString("id"))
        }
        return out
    }

    /** A playlist's whole description. Blocks. */
    fun playlistComment(context: Context, id: String): String {
        val c = config(context) ?: throw IOException("No server set up.")
        return call(c, "getPlaylist", mapOf("id" to id)).optJSONObject("playlist")?.optString("comment").orEmpty()
    }

    /** Saves [text] as a hidden playlist's description, making it (named [name]) if [id] is null. Returns its id. Blocks. */
    fun writePlaylistComment(context: Context, id: String?, name: String, text: String): String {
        val c = config(context) ?: throw IOException("No server set up.")
        val playlistId = id ?: call(c, "createPlaylist", mapOf("name" to name))
            .optJSONObject("playlist")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: playlistsNamed(context, name)[name]
            ?: throw IOException("The server didn't make the playlist.")
        call(c, "updatePlaylist", mapOf("playlistId" to playlistId, "comment" to text, "public" to "false"), post = true)
        return playlistId
    }

    /** Deletes one of this user's playlists. Blocks. */
    fun deletePlaylist(context: Context, id: String) {
        val c = config(context) ?: throw IOException("No server set up.")
        call(c, "deletePlaylist", mapOf("id" to id))
    }

    // ---- Copy to Navidrome (see NavidromeMirror in :core) ----

    /** What's starred on the server now: song ids, album ids. Blocks. */
    fun starred(context: Context): Pair<Set<String>, Set<String>> {
        val c = config(context) ?: throw IOException("No server set up.")
        val s = call(c, "getStarred2", emptyMap()).optJSONObject("starred2") ?: JSONObject()
        fun ids(key: String): Set<String> {
            val a = s.optJSONArray(key) ?: return emptySet()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotEmpty() } }.toSet()
        }
        return ids("song") to ids("album")
    }

    /** This user's playlists, with descriptions (copies are found by theirs). Blocks. */
    fun ownPlaylists(context: Context): List<com.linkedplayer.shared.NavidromeMirror.ServerPlaylist> {
        val c = config(context) ?: throw IOException("No server set up.")
        val list = call(c, "getPlaylists", emptyMap()).optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray()
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("owner", c.user) != c.user) return@mapNotNull null
            com.linkedplayer.shared.NavidromeMirror.ServerPlaylist(o.optString("id"), o.optString("name"), o.optString("comment"), o.optInt("songCount"))
        }
    }

    /** Stars ([on]) or unstars songs and albums, 100 at a time. Blocks. */
    fun setStars(context: Context, songs: List<String>, albums: List<String>, on: Boolean) {
        val c = config(context) ?: throw IOException("No server set up.")
        val all = songs.map { "id" to it } + albums.map { "albumId" to it }
        all.chunked(100).forEach { call(c, if (on) "star" else "unstar", emptyMap(), post = true, multi = it) }
    }

    /** Gives a copied playlist its songs (making it first if [w] has no server id). Blocks. */
    fun writeCopiedPlaylist(context: Context, w: com.linkedplayer.shared.NavidromeMirror.Write) {
        val c = config(context) ?: throw IOException("No server set up.")
        val songs = w.songs.map { "songId" to it }
        val serverId = w.serverId
        if (serverId != null) {
            call(c, "createPlaylist", mapOf("playlistId" to serverId), post = true, multi = songs)
            return
        }
        val id = call(c, "createPlaylist", mapOf("name" to w.name), post = true, multi = songs)
            .optJSONObject("playlist")?.optString("id")?.takeIf { it.isNotBlank() }
            ?: throw IOException("The server didn't make the playlist “${w.name}”.")
        call(c, "updatePlaylist", mapOf("playlistId" to id, "comment" to com.linkedplayer.shared.NavidromeMirror.MARK + w.appId, "public" to "false"), post = true)
    }

    fun renamePlaylist(context: Context, id: String, name: String) {
        val c = config(context) ?: throw IOException("No server set up.")
        call(c, "updatePlaylist", mapOf("playlistId" to id, "name" to name), post = true)
    }

    // ---- Library sync ----

    /** Downloads the server's full song list. Blocks. Returns how many songs it has. */
    fun sync(context: Context): Int {
        val c = config(context) ?: throw IOException("No server set up.")
        val all = ArrayList<JSONObject>()
        // Fast path: an empty search returns everything on Navidrome and most servers.
        var offset = 0
        while (true) {
            val res = call(c, "search3", mapOf("query" to "", "songCount" to "500", "songOffset" to "$offset", "artistCount" to "0", "albumCount" to "0"))
            val arr = res.optJSONObject("searchResult3")?.optJSONArray("song") ?: JSONArray()
            for (i in 0 until arr.length()) all.add(arr.getJSONObject(i))
            if (arr.length() < 500) break
            offset += 500
        }
        // Fallback: walk every album.
        if (all.isEmpty()) {
            var albumOffset = 0
            while (true) {
                val res = call(c, "getAlbumList2", mapOf("type" to "alphabeticalByName", "size" to "500", "offset" to "$albumOffset"))
                val albums = res.optJSONObject("albumList2")?.optJSONArray("album") ?: JSONArray()
                for (i in 0 until albums.length()) {
                    val id = albums.getJSONObject(i).optString("id")
                    val album = call(c, "getAlbum", mapOf("id" to id)).optJSONObject("album")
                    val s = album?.optJSONArray("song") ?: continue
                    for (j in 0 until s.length()) all.add(s.getJSONObject(j))
                }
                if (albums.length() < 500) break
                albumOffset += 500
            }
        }
        val out = JSONArray()
        all.forEach { out.put(it) }
        if (config(context) != c) throw IOException("The server was changed while its songs were loading.")
        val tmp = File(context.filesDir, "server_library.json.tmp")
        tmp.writeText(out.toString())
        if (!tmp.renameTo(File(context.filesDir, "server_library.json"))) throw IOException("Couldn't save the server's song list.")
        prefs(context).edit().putLong("lastSync", System.currentTimeMillis()).apply()
        readLibrary(context)
        return songs.size
    }

    /** Our song id for a server song id. */
    fun songIdFor(serverId: String): Long = remoteId("song:$serverId")

    /** Our album id for a server album id (before [Dedup] joins it to a phone album). */
    fun albumIdFor(serverAlbumId: String): Long = remoteId("album:$serverAlbumId")

    /**
     * Songs like [serverId] (a server song id), from the server's similar-music lookup (Navidrome
     * asks Last.fm), as our song ids. Blocking. Empty when the server has nothing or isn't set up.
     */
    fun similarSongs(context: Context, serverId: String, count: Int = 60): List<Long> {
        val c = config(context) ?: return emptyList()
        val root = call(c, "getSimilarSongs", mapOf("id" to serverId, "count" to count.toString()))
        val arr = root.optJSONObject("similarSongs")?.optJSONArray("song") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let(::songIdFor) }
    }

    /** 63-bit hash made negative: a stable id for a server song or album that can't clash with phone ids. */
    private fun remoteId(key: String): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64-bit
        for (ch in key) {
            h = h xor ch.code.toLong()
            h *= 0x100000001b3L
        }
        return -((h and Long.MAX_VALUE) % (Long.MAX_VALUE - 1)) - 1
    }

    private val isoFormats = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")

    private fun parseDateSec(s: String?): Long {
        if (s.isNullOrBlank()) return 0
        for (f in isoFormats) {
            try {
                val fmt = SimpleDateFormat(f, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                return (fmt.parse(s)?.time ?: continue) / 1000
            } catch (e: Exception) {
                // try the next pattern
            }
        }
        return 0
    }

    private fun readLibrary(context: Context) {
        val file = File(context.filesDir, "server_library.json")
        if (config == null || !file.exists()) {
            tracks = emptyMap()
            songs = emptyList()
            return
        }
        val arr = try {
            JSONArray(file.readText())
        } catch (e: Exception) {
            JSONArray()
        }
        val newTracks = HashMap<Long, RemoteTrack>()
        val newSongs = ArrayList<Song>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optBoolean("isVideo")) continue
            val serverId = o.optString("id")
            if (serverId.isBlank()) continue
            val id = remoteId("song:$serverId")
            val artist = o.optString("artist").ifBlank { UNKNOWN_ARTIST }
            val albumArtist = o.optJSONArray("albumArtists")?.optJSONObject(0)?.optString("name")
                ?: o.optString("displayAlbumArtist", "")
            newSongs.add(
                Song(
                    id = id,
                    title = o.optString("title").ifBlank { "Unknown title" },
                    artist = artist,
                    album = o.optString("album").ifBlank { UNKNOWN_ALBUM },
                    durationMs = o.optLong("duration") * 1000,
                    albumId = remoteId("album:" + o.optString("albumId", o.optString("album"))),
                    albumArtist = albumArtist.takeIf { it != artist } ?: "",
                    year = o.optInt("year"),
                    track = o.optInt("discNumber") * 1000 + o.optInt("track"),
                    dateAdded = parseDateSec(o.optString("created")),
                    path = null,
                    genre = o.optString("genre"),
                )
            )
            newTracks[id] = RemoteTrack(
                serverId = serverId,
                coverArt = o.optString("coverArt").ifBlank { null },
                suffix = o.optString("suffix"),
                bitRate = o.optInt("bitRate"),
                sampleRate = o.optInt("samplingRate"),
                bitDepth = o.optInt("bitDepth"),
                channels = o.optInt("channelCount", 2),
                size = o.optLong("size"),
                albumServerId = o.optString("albumId"),
                path = o.optString("path"),
                trackGain = gainOf(o, "trackGain"),
                albumGain = gainOf(o, "albumGain"),
            )
        }
        tracks = newTracks
        songs = newSongs
        rememberServerIds(context, newTracks.values.map { it.serverId })
    }

    private fun gainOf(song: JSONObject, key: String): Double? =
        song.optJSONObject("replayGain")?.takeIf { it.has(key) }?.optDouble(key)?.takeIf { it.isFinite() }

    /**
     * Every server id this phone has seen, so a song whose id the server later changed can still be
     * named (and found again by its path) in server sync, instead of looking like a phone-only song.
     */
    private var knownIds: Map<Long, String>? = null

    private fun idsFile(context: Context) = File(context.filesDir, "server_ids.txt")

    private fun rememberServerIds(context: Context, ids: List<String>) {
        val known = knownIds ?: loadKnownIds(context)
        val fresh = ids.filter { remoteId("song:$it") !in known }
        if (fresh.isEmpty()) return
        knownIds = known + fresh.associateBy { remoteId("song:$it") }
        runCatching { idsFile(context).appendText(fresh.joinToString("\n", postfix = "\n")) }
    }

    private fun loadKnownIds(context: Context): Map<Long, String> =
        runCatching { idsFile(context).readLines().filter { it.isNotBlank() }.associateBy { remoteId("song:$it") } }
            .getOrDefault(emptyMap()).also { knownIds = it }

    /** The server id a (possibly no longer listed) server song id stood for, if this phone ever saw it. */
    fun serverIdEverSeen(context: Context, songId: Long): String? {
        if (!isRemote(songId)) return null
        return (knownIds ?: loadKnownIds(context))[songId]
    }

    /** A server song's title, artist and album, if the server still knows the id (blocks). */
    fun songName(context: Context, serverId: String): Triple<String, String, String>? {
        val c = config(context) ?: return null
        return runCatching {
            val song = call(c, "getSong", mapOf("id" to serverId)).getJSONObject("song")
            Triple(song.optString("title"), song.optString("artist"), song.optString("album"))
        }.getOrNull()?.takeIf { it.first.isNotBlank() }
    }

    /** The server's songs right now: server id → file path (for server sync's path matching). */
    fun currentPaths(context: Context): Map<String, String> {
        load(context)
        return tracks.values.filter { it.path.isNotBlank() }.associate { it.serverId to it.path }
    }
}

/** Album art for any song: from the phone's files, or the server's cover art for streamed songs. */
object ArtLoader {
    private val coverDir = { context: Context -> File(context.cacheDir, "covers").apply { mkdirs() } }

    /** Blocks; call off the main thread. */
    fun load(context: Context, songId: Long, size: Int): Bitmap? {
        if (RemoteLibrary.isRemote(songId)) return loadRemote(context, songId, size)
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            context.contentResolver.loadThumbnail(songUri(songId), Size(size, size), null)
        } catch (e: Exception) {
            null
        }
    }

    private fun loadRemote(context: Context, songId: Long, size: Int): Bitmap? {
        val art = RemoteLibrary.track(context, songId)?.coverArt ?: return null
        // Covers are kept on the phone so they show offline and don't use data twice.
        val file = File(coverDir(context), "${art.hashCode()}_$size.jpg")
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
        val url = RemoteLibrary.coverUrl(context, songId, size) ?: return null
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            val bytes = try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
            // Kept only when it's a picture (a server can answer with an error text), and never half-written.
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
                val tmp = File.createTempFile("cover", null, file.parentFile)
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) tmp.delete()
            }
        } catch (e: Exception) {
            null
        }
    }
}
