package com.linkedplayer.app.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import com.linkedplayer.app.common.objects
import com.linkedplayer.app.common.replaceText
import com.linkedplayer.app.common.text
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.UNKNOWN_ALBUM
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.shared.AudioFormat
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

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
) {
    val codec: String get() = AudioFormat.codec(suffix, bitDepth, bitRate)
    val lossless: Boolean get() = AudioFormat.isLossless(suffix, bitDepth, bitRate)
}

/**
 * The music server this phone is connected to: which one, how songs are streamed from it, and its
 * songs as of the last sync. (Talking to it is [Subsonic].) Server songs get negative ids so they
 * never clash with songs stored on the phone.
 */
object RemoteLibrary {
    private const val SONGS_FILE = "server_library.json"

    @Volatile
    private var server: Subsonic? = null
    @Volatile
    private var tracks: Map<Long, RemoteTrack> = emptyMap()
    @Volatile
    private var songs: List<Song> = emptyList()
    private var loaded = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("server", Context.MODE_PRIVATE)

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        fun saved(key: String) = p.getString(key, "").orEmpty()
        server = p.getString("url", null)?.let { Subsonic(it, saved("user"), saved("salt"), saved("token")) }
        readSongs(context)
    }

    /** The connected server, or null. */
    fun server(context: Context): Subsonic? {
        load(context)
        return server
    }

    /** The connected server, for work that needs one. */
    fun serverOrThrow(context: Context): Subsonic = server(context) ?: throw IOException("No server set up.")

    fun isRemote(songId: Long): Boolean = songId < 0

    fun track(context: Context, songId: Long): RemoteTrack? {
        load(context)
        return tracks[songId]
    }

    /** The server's songs as of the last sync (none if no server is set up). */
    fun songs(context: Context): List<Song> {
        load(context)
        return songs
    }

    // ---- Connecting and syncing ----

    /** Checks the address and login, then saves them. Blocks. Throws with a readable message. */
    fun connect(context: Context, address: String, user: String, password: String) {
        val new = Subsonic.of(address, user, password)
        new.ping()
        // Another server or user: a sync before its songs are here must not name this phone's songs by the old ones.
        if (server(context)?.key.let { it != null && it != new.key }) forgetSongs(context)
        prefs(context).edit { putString("url", new.baseUrl).putString("user", new.user).putString("salt", new.salt).putString("token", new.token) }
        server = new
    }

    fun disconnect(context: Context) {
        prefs(context).edit { clear() }
        forgetSongs(context)
        server = null
    }

    private fun forgetSongs(context: Context) {
        File(context.filesDir, SONGS_FILE).delete()
        tracks = emptyMap()
        songs = emptyList()
    }

    /** Gets the server's full song list. Blocks. Returns how many songs it has. */
    fun sync(context: Context): Int {
        val from = serverOrThrow(context)
        val all = from.allSongs()
        if (server(context) != from) throw IOException("The server was changed while its songs were loading.")
        if (!File(context.filesDir, SONGS_FILE).replaceText(JSONArray(all).toString())) throw IOException("Couldn't save the server's song list.")
        show(context, all)
        return songs.size
    }

    private fun readSongs(context: Context) {
        val file = File(context.filesDir, SONGS_FILE)
        if (server != null && file.exists()) show(context, runCatching { JSONArray(file.readText()) }.getOrNull().objects())
    }

    /** Puts the server's songs in, from what it says about them. */
    private fun show(context: Context, all: List<JSONObject>) {
        val listed = all.filter { !it.optBoolean("isVideo") && it.text("id") != null }.map { songFrom(it) to trackFrom(it) }
        tracks = listed.associate { (song, track) -> song.id to track }
        songs = listed.map { it.first }
        rememberServerIds(context, listed.map { it.second.serverId })
    }

    private fun songFrom(o: JSONObject): Song {
        val artist = o.text("artist") ?: UNKNOWN_ARTIST
        val albumArtist = o.optJSONArray("albumArtists")?.optJSONObject(0)?.optString("name") ?: o.optString("displayAlbumArtist")
        return Song(
            id = songIdFor(o.optString("id")),
            title = o.text("title") ?: "Unknown title",
            artist = artist,
            album = o.text("album") ?: UNKNOWN_ALBUM,
            durationMs = o.optLong("duration") * 1000,
            albumId = albumIdFor(o.optString("albumId", o.optString("album"))),
            albumArtist = albumArtist.takeIf { it != artist }.orEmpty(),
            year = o.optInt("year"),
            track = o.optInt("discNumber") * 1000 + o.optInt("track"),
            dateAdded = Subsonic.seconds(o.optString("created")),
            path = null,
            genre = o.optString("genre"),
        )
    }

    private fun trackFrom(o: JSONObject): RemoteTrack {
        fun gain(of: String) = o.optJSONObject("replayGain")?.optDouble(of)?.takeIf { it.isFinite() } // (NaN when it has none)
        return RemoteTrack(
            serverId = o.optString("id"),
            coverArt = o.text("coverArt"),
            suffix = o.optString("suffix"),
            bitRate = o.optInt("bitRate"),
            sampleRate = o.optInt("samplingRate"),
            bitDepth = o.optInt("bitDepth"),
            channels = o.optInt("channelCount", 2),
            size = o.optLong("size"),
            albumServerId = o.optString("albumId"),
            path = o.optString("path"),
            trackGain = gain("trackGain"),
            albumGain = gain("albumGain"),
        )
    }

    /** The server's songs right now: server id → file path (for server sync's path matching). */
    fun currentPaths(context: Context): Map<String, String> {
        load(context)
        return tracks.values.filter { it.path.isNotBlank() }.associate { it.serverId to it.path }
    }

    // ---- Quality and load-ahead settings ----

    private fun quality(context: Context, key: String, usually: StreamQuality) =
        prefs(context).getString(key, null).let { saved -> StreamQuality.entries.firstOrNull { it.name == saved } } ?: usually

    fun wifiQuality(context: Context): StreamQuality = quality(context, "wifiQuality", StreamQuality.Original)
    fun mobileQuality(context: Context): StreamQuality = quality(context, "mobileQuality", StreamQuality.High)
    fun setWifiQuality(context: Context, q: StreamQuality) = prefs(context).edit { putString("wifiQuality", q.name) }
    fun setMobileQuality(context: Context, q: StreamQuality) = prefs(context).edit { putString("mobileQuality", q.name) }

    fun preloadCount(context: Context): Int = prefs(context).getInt("preload", 3)
    fun setPreloadCount(context: Context, n: Int) = prefs(context).edit { putInt("preload", n) }

    /** Load the whole playing song while streaming, not a few minutes at a time (see StreamCache.loadControl). */
    fun wholeSong(context: Context): Boolean = prefs(context).getBoolean("wholeSong", true)
    fun setWholeSong(context: Context, on: Boolean) = prefs(context).edit { putBoolean("wholeSong", on) }

    fun cacheSizeMb(context: Context): Int = prefs(context).getInt("cacheMb", 1024)
    fun setCacheSizeMb(context: Context, mb: Int) = prefs(context).edit { putInt("cacheMb", mb) }

    /** The quality for the connection right now: mobile data (or any metered one) has its own. */
    fun currentQuality(context: Context): StreamQuality {
        val network = context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork) }
        val metered = network != null && !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return if (metered) mobileQuality(context) else wifiQuality(context)
    }

    // ---- Addresses ----

    /** Stream address for a song at [quality]. */
    fun streamUri(context: Context, songId: Long, quality: StreamQuality): Uri? {
        val id = "id" to (track(context, songId)?.serverId ?: return null)
        // Converted streams have no file size unless asked to estimate one; without it the
        // player can't tell the song's length or seek in it.
        return server(context)?.run {
            if (quality == StreamQuality.Original) url("stream", id, "format" to "raw")
            else url("stream", id, "maxBitRate" to "${quality.kbps}", "format" to "mp3", "estimateContentLength" to "true")
        }?.toUri()
    }

    /** Same song + quality = same cache entry, even though the login part of the URL changes. */
    fun cacheKey(songId: Long, quality: StreamQuality): String = "server:$songId@${quality.name}"

    fun coverUrl(context: Context, songId: Long, size: Int): String? =
        track(context, songId)?.coverArt?.let { server(context)?.url("getCoverArt", "id" to it, "size" to "$size") }

    // ---- Ids ----

    /** Our song id for a server song id. */
    fun songIdFor(serverId: String): Long = remoteId("song:$serverId")

    /** Our album id for a server album id (before [Dedup] joins it to a phone album). */
    fun albumIdFor(serverAlbumId: String): Long = remoteId("album:$serverAlbumId")

    /** 63-bit hash made negative: a stable id for a server song or album that can't clash with phone ids. */
    private fun remoteId(key: String): Long {
        var h = -0x340d631b7bdddcdbL // FNV-1a 64-bit
        for (ch in key) h = (h xor ch.code.toLong()) * 0x100000001b3L
        return -((h and Long.MAX_VALUE) % (Long.MAX_VALUE - 1)) - 1
    }

    /**
     * Every server id this phone has seen, so a song whose id the server later changed can still be
     * named (and found again by its path) in server sync, instead of looking like a phone-only song.
     */
    private var seenIds: Map<Long, String>? = null

    private fun idsFile(context: Context) = File(context.filesDir, "server_ids.txt")

    private fun seenIds(context: Context): Map<Long, String> = seenIds
        ?: runCatching { idsFile(context).readLines().filter { it.isNotBlank() }.associateBy(::songIdFor) }.getOrDefault(emptyMap()).also { seenIds = it }

    private fun rememberServerIds(context: Context, ids: List<String>) {
        val seen = seenIds(context)
        val fresh = ids.associateBy(::songIdFor).filterKeys { it !in seen }
        if (fresh.isEmpty()) return
        seenIds = seen + fresh
        runCatching { idsFile(context).appendText(fresh.values.joinToString("\n", postfix = "\n")) }
    }

    /** The server id a (possibly no longer listed) server song id stood for, if this phone ever saw it. */
    fun serverIdEverSeen(context: Context, songId: Long): String? = if (isRemote(songId)) seenIds(context)[songId] else null
}
