package com.linkedplayer.app.wear

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/** A song copied to the watch. Ids match the phone app's song ids. */
data class WSong(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val albumId: Long,
    val durationMs: Long,
    /** disc * 1000 + track */
    val track: Int,
    /** File type when copied to the watch (empty for songs only streamed). */
    val ext: String,
    /** The song's id on the server, for streaming; null for songs only on the phone. */
    val sid: String? = null,
    /** The server's cover id. */
    val coverArt: String? = null,
    /** True when its file is on the watch; false when it streams from the server. */
    val local: Boolean = true,
    /** Copy the server's file as it is (already small and lossy), not converted to MP3 320. */
    val raw: Boolean = false,
)

data class WPlaylist(val id: String, val name: String, val songIds: List<Long>, val groups: List<List<Long>>, val synced: Boolean = true)

/** The server the watch streams from (through Tailscale Funnel), with the phone's login token. */
data class WServer(val url: String, val user: String, val token: String, val salt: String) {
    private fun auth() = "u=" + Uri.encode(user) + "&t=" + token + "&s=" + salt + "&v=1.16.1&c=LinkedWatch"

    /** MP3 320, converted by the server: small enough to stream over the watch's connection. */
    fun streamUrl(sid: String) = "$url/rest/stream?id=" + Uri.encode(sid) + "&maxBitRate=320&format=mp3&estimateContentLength=true&" + auth()

    /** The server's file as it is (no converting: much quicker for files already small). */
    fun rawUrl(sid: String) = "$url/rest/stream?id=" + Uri.encode(sid) + "&format=raw&" + auth()

    fun similarUrl(sid: String, count: Int = 60) = "$url/rest/getSimilarSongs?id=" + Uri.encode(sid) + "&count=$count&f=json&" + auth()

    fun coverUrl(coverArt: String, size: Int = 300) = "$url/rest/getCoverArt?id=" + Uri.encode(coverArt) + "&size=$size&" + auth()
}

/** The list the phone sends (see WatchSync on the phone). */
class Manifest(
    /** Songs to copy to the watch. */
    val songs: List<WSong>,
    /** Other server songs, to stream. */
    val catalog: List<WSong>,
    val playlists: List<WPlaylist>,
    val favorites: List<Long>,
    val favoriteAlbums: Set<Long>,
    val groups: List<List<Long>>,
    val smartShuffle: Boolean,
    val server: WServer?,
)

data class WAlbum(val id: Long, val title: String, val artist: String, val songs: List<WSong>)

class WatchLibraryData(
    /** Only songs whose files are on the watch. */
    val songs: List<WSong>,
    val playlists: List<WPlaylist>,
    val favorites: List<Long>,
    val favoriteAlbums: Set<Long>,
    val groups: List<List<Long>>,
    val smartShuffle: Boolean,
    /** Set when streaming is set up on the phone and on here. */
    val server: WServer? = null,
    /** Streaming is set up on the phone (even if turned off on the watch). */
    val canStream: Boolean = false,
) {
    val byId: Map<Long, WSong> = songs.associateBy { it.id }
    val localCount: Int get() = songs.count { it.local }

    val albums: List<WAlbum> by lazy {
        songs.groupBy { it.albumId }.map { (id, list) ->
            val sorted = list.sortedBy { it.track }
            WAlbum(id, sorted.first().album, sorted.first().albumArtist.ifBlank { sorted.first().artist }, sorted)
        }.sortedWith(compareBy({ it.id !in favoriteAlbums }, { nameKey(it.artist) }, { nameKey(it.title) }))
    }

    val artists: List<Pair<String, List<WSong>>> by lazy {
        songs.groupBy { it.albumArtist.ifBlank { it.artist } }
            .map { (name, list) -> name to list.sortedWith(compareBy({ nameKey(it.album) }, { it.track })) }
            .sortedBy { nameKey(it.first) }
    }

    fun songsFor(ids: List<Long>): List<WSong> = ids.mapNotNull { byId[it] }

    companion object {
        val EMPTY = WatchLibraryData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), true)
    }
}

/**
 * A radio from [seed]: songs like it from the server (its similar-songs lookup), as songs in
 * the watch library, with linked groups added whole and in order. Blocking (network).
 */
fun watchRadio(lib: WatchLibraryData, seed: WSong): List<WSong> {
    val server = lib.server ?: return emptyList()
    val sid = seed.sid ?: return emptyList()
    val text = runCatching { java.net.URL(server.similarUrl(sid)).readText() }.getOrNull() ?: return emptyList()
    val arr = runCatching {
        JSONObject(text).getJSONObject("subsonic-response").optJSONObject("similarSongs")?.optJSONArray("song")
    }.getOrNull() ?: return emptyList()
    val bySid = lib.songs.filter { it.sid != null }.associateBy { it.sid }
    val picks = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("id")?.let { bySid[it] } }
    val groupOf = HashMap<Long, List<Long>>()
    lib.groups.forEach { g -> g.forEach { groupOf[it] = g } }
    val out = LinkedHashSet<WSong>()
    for (s in listOf(seed) + picks) {
        val group = groupOf[s.id]
        if (group == null) out += s else group.mapNotNull { lib.byId[it] }.forEach { out += it }
    }
    return out.toList()
}

/** "The Beatles" sorts as "beatles" (the same rule as the phone). */
fun nameKey(s: String): String = com.linkedplayer.shared.nameKey(s)

/**
 * The music copied to the watch: a list from the phone (library.json) and one file per song in
 * files/music. Screens read [data]; the sync and the player call [load] after changes.
 */
object WatchLibrary {
    private val main = Handler(Looper.getMainLooper())

    var data by mutableStateOf(WatchLibraryData.EMPTY)
        private set
    @Volatile private var current: WatchLibraryData = WatchLibraryData.EMPTY
    @Volatile private var loaded = false

    fun musicDir(context: Context) = File(context.filesDir, "music").apply { mkdirs() }
    fun artDir(context: Context) = File(context.filesDir, "art").apply { mkdirs() }
    private fun listFile(context: Context) = File(context.filesDir, "library.json")

    fun file(context: Context, s: WSong) = File(musicDir(context), "${s.id}.${s.ext}")
    fun artFile(context: Context, albumId: Long) = File(artDir(context), "$albumId.jpg")

    /** The library as of now, loading it first if needed. Safe on any thread. */
    fun snapshot(context: Context): WatchLibraryData {
        if (!loaded) load(context)
        return current
    }

    /** Stream server songs that aren't copied (a switch on the watch's first screen). */
    fun streamingOn(context: Context): Boolean = context.getSharedPreferences("sync", Context.MODE_PRIVATE).getBoolean("streaming", true)

    fun setStreaming(context: Context, on: Boolean) {
        context.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putBoolean("streaming", on).apply()
        load(context)
    }

    /**
     * Reads library.json: the copied songs whose files are here, plus (with streaming) every
     * other server song. Blocking (a file of a few MB at most).
     */
    fun load(context: Context) {
        val text = runCatching { listFile(context).readText() }.getOrNull()
        val m = text?.let { runCatching { parse(it) }.getOrNull() }
        val result = if (m == null) WatchLibraryData.EMPTY else {
            val server = m.server?.takeIf { streamingOn(context) }
            val songs = ArrayList<WSong>()
            for (s in m.songs) {
                when {
                    file(context, s).exists() -> songs += s.copy(local = true)
                    server != null && s.sid != null -> songs += s.copy(local = false)
                }
            }
            if (server != null) m.catalog.forEach { songs += it.copy(local = false) }
            // Favorites changed on the watch that the phone hasn't heard about yet.
            var favorites = m.favorites
            for ((id, on) in Outbox.pendingFavorites(context)) {
                favorites = if (on) listOf(id) + favorites.filter { it != id } else favorites.filter { it != id }
            }
            WatchLibraryData(songs, m.playlists, favorites, m.favoriteAlbums, m.groups, m.smartShuffle, server, m.server != null)
        }
        current = result
        loaded = true
        main.post { data = result }
    }

    /** Favorites or unfavorites a song here; the phone gets the change through the [Outbox]. */
    fun setFavorite(context: Context, id: Long, on: Boolean) {
        Outbox.favorite(context, id, on)
        val c = current
        val favorites = if (on) listOf(id) + c.favorites.filter { it != id } else c.favorites.filter { it != id }
        val updated = WatchLibraryData(c.songs, c.playlists, favorites, c.favoriteAlbums, c.groups, c.smartShuffle, c.server, c.canStream)
        current = updated
        main.post { data = updated }
    }

    /** Saves a new list from the phone (songs appear as their files arrive). */
    fun saveList(context: Context, json: String) {
        val tmp = File(context.filesDir, "library.json.tmp")
        tmp.writeText(json)
        tmp.renameTo(listFile(context))
    }

    /** The phone's list: songs to copy, songs to stream, playlists and the server. */
    fun parse(json: String): Manifest {
        val o = JSONObject(json)
        fun longs(arr: JSONArray?) = (0 until (arr?.length() ?: 0)).map { arr!!.getLong(it) }
        fun groups(arr: JSONArray?) = (0 until (arr?.length() ?: 0)).map { longs(arr!!.getJSONArray(it)) }
        fun songs(arr: JSONArray?) = (0 until (arr?.length() ?: 0)).map { i ->
            val s = arr!!.getJSONObject(i)
            WSong(
                id = s.getLong("id"), title = s.optString("t"), artist = s.optString("a"),
                album = s.optString("al"), albumArtist = s.optString("aa"), albumId = s.optLong("aid"),
                durationMs = s.optLong("d"), track = s.optInt("n"), ext = s.optString("x", ""),
                sid = s.optString("sid").ifBlank { null }, coverArt = s.optString("ca").ifBlank { null },
                raw = s.optInt("r", 0) == 1,
            )
        }
        val playlists = o.optJSONArray("playlists")?.let { arr ->
            (0 until arr.length()).map { i ->
                val p = arr.getJSONObject(i)
                WPlaylist(
                    p.getString("id"), p.optString("name"), longs(p.optJSONArray("songs")),
                    groups(p.optJSONArray("groups")), p.optBoolean("synced", true),
                )
            }
        }.orEmpty()
        val server = o.optJSONObject("server")?.let {
            WServer(it.optString("url").trimEnd('/'), it.optString("u"), it.optString("t"), it.optString("s"))
        }?.takeIf { it.url.startsWith("http") }
        return Manifest(
            songs(o.optJSONArray("songs")).map { it.copy(ext = it.ext.ifBlank { "mp3" }) },
            songs(o.optJSONArray("catalog")),
            playlists, longs(o.optJSONArray("favorites")), longs(o.optJSONArray("favoriteAlbums")).toSet(),
            groups(o.optJSONArray("groups")), o.optBoolean("smartShuffle", true), server,
        )
    }

    fun uriFor(context: Context, s: WSong): Uri = Uri.fromFile(file(context, s))
}

/**
 * Shuffle that keeps linked songs together and in order (the same rule as the phone app's
 * LinkedShuffle). Smart shuffle also spaces each artist's songs out through the list.
 */
object WatchShuffle {
    fun shuffle(songs: List<WSong>, groups: List<List<Long>>, smart: Boolean, random: Random = Random.Default): List<WSong> =
        com.linkedplayer.shared.linkedShuffle(songs, groups, { it.id }, { it.albumArtist.ifBlank { it.artist } }, smart, random)
}
