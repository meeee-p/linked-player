package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import com.linkedplayer.shared.Framing
import com.linkedplayer.shared.WearPaths
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Music for the watch to play by itself: which playlists to copy (chosen on the phone), plus
 * Favorite Songs and favorite albums. The watch asks for the list ([manifest]) and then for each
 * song's file ([writeSong]) over Data Layer channels, answered by [WearBridge].
 *
 * Songs that are on the server are sent as MP3 320, converted by the server (smaller and quick to
 * copy over Bluetooth). Songs only on the phone are sent as they are: Android can't make MP3s.
 *
 * Channel data is framed so the watch can tell a whole file from a cut-off one: blocks of
 * [length:int][bytes], then 0 when done, or -1 if something went wrong.
 */
object WatchSync {
    const val MANIFEST_PATH = WearPaths.SYNC_MANIFEST
    const val FILE_PREFIX = WearPaths.SYNC_FILE_PREFIX
    /** Message to the watch: "start syncing now" (handled by the watch app's listener). */
    const val SYNC_REQUEST_PATH = WearPaths.WATCH_SYNC_NOW

    private fun prefs(context: Context) = context.getSharedPreferences("watch", Context.MODE_PRIVATE)

    // ---- What to sync ----

    fun playlistIds(context: Context): Set<String> =
        prefs(context).getStringSet("playlists", emptySet())?.toSet() ?: emptySet()

    fun setPlaylist(context: Context, id: String, on: Boolean) {
        val now = playlistIds(context).let { if (on) it + id else it - id }
        prefs(context).edit().putStringSet("playlists", now).apply()
    }

    fun favoriteSongs(context: Context): Boolean = prefs(context).getBoolean("favorites", true)
    fun setFavoriteSongs(context: Context, on: Boolean) = prefs(context).edit().putBoolean("favorites", on).apply()

    fun favoriteAlbums(context: Context): Boolean = prefs(context).getBoolean("favoriteAlbums", true)

    /** How much the watch keeps of songs it streams (its stream cache), in MB. */
    fun watchCacheMb(context: Context): Int = prefs(context).getInt("cacheMb", 500)
    fun setWatchCacheMb(context: Context, mb: Int) = prefs(context).edit().putInt("cacheMb", mb).apply()

    /** Asks the watch to empty its stream cache. */
    fun clearWatchCache(context: Context, done: (Boolean) -> Unit = {}) = sendToWatch(context, WearPaths.WATCH_CLEAR_CACHE, done)
    fun setFavoriteAlbums(context: Context, on: Boolean) = prefs(context).edit().putBoolean("favoriteAlbums", on).apply()

    // ---- Where each song comes from ----

    /** [raw]: the server's file is copied as it is (see [copyAsIs]); otherwise it's converted to MP3 320. */
    private class Source(val serverId: Long?, val localUri: Uri?, val ext: String, val raw: Boolean = false)

    private val SMALL_LOSSY = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus")

    /**
     * Server files already small and lossy (MP3, AAC, Ogg, Opus at 320 kbps or less) are copied as
     * they are: the same sound as converting them to MP3 320, without making the server convert
     * every song (which made syncing the watch slow). Lossless and bigger files are converted.
     */
    fun copyAsIs(t: RemoteTrack?): Boolean =
        t != null && t.suffix.lowercase() in SMALL_LOSSY && t.bitRate in 1..330

    private fun sourceFor(context: Context, id: Long, phoneToServer: Map<Long, Long>): Source? {
        val serverId = if (RemoteLibrary.isRemote(id)) id else phoneToServer[id]
        if (serverId != null && RemoteLibrary.streamUri(context, serverId, StreamQuality.High) != null) {
            val t = RemoteLibrary.track(context, serverId)
            return if (copyAsIs(t)) Source(serverId, null, t!!.suffix.lowercase(), raw = true) else Source(serverId, null, "mp3")
        }
        val local = when {
            !RemoteLibrary.isRemote(id) -> songUri(id)
            else -> Downloads.localUri(context, id)
        } ?: return null
        return Source(null, local, extensionOf(context, local))
    }

    private fun extensionOf(context: Context, uri: Uri): String {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return when {
            mime == "audio/flac" || mime == "audio/x-flac" -> "flac"
            mime == "audio/mpeg" -> "mp3"
            mime == "audio/mp4" || mime == "audio/x-m4a" || mime == "audio/aac" -> "m4a"
            !fromMime.isNullOrBlank() -> fromMime
            else -> uri.lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.length in 2..4 } ?: "mp3"
        }
    }

    // ---- The list ----

    // ---- Streaming on the watch ----

    /**
     * The server address the watch uses: one it can reach without Tailscale (Tailscale Funnel).
     * Defaults to the phone's address when that's already an https ….ts.net one.
     */
    fun watchServerUrl(context: Context): String {
        prefs(context).getString("serverUrl", null)?.let { return it }
        val phone = RemoteLibrary.config(context)?.baseUrl.orEmpty()
        return if (phone.startsWith("https://") && phone.contains(".ts.net")) phone else ""
    }

    fun setWatchServerUrl(context: Context, url: String) {
        prefs(context).edit().putString("serverUrl", url.trim().trimEnd('/')).apply()
    }

    private fun songJson(s: Song, ext: String?, sid: String?, coverArt: String?, raw: Boolean = false): JSONObject {
        val o = JSONObject()
            .put("id", s.id).put("t", s.title).put("a", s.artist).put("al", s.album)
            .put("aa", s.libraryArtist).put("aid", s.albumId).put("d", s.durationMs).put("n", s.track)
        if (ext != null) o.put("x", ext)
        // "r": copy the server's file as it is, not converted to MP3 320.
        if (raw) o.put("r", 1)
        if (sid != null) o.put("sid", sid)
        if (coverArt != null) o.put("ca", coverArt)
        return o
    }

    /**
     * Everything the watch should know, as JSON. Blocking: loads the library.
     *
     * - `songs`: songs to copy to the watch (favorites, favorite albums, chosen playlists)
     * - `catalog`: every other server song, to stream (when `server` is set)
     * - `playlists`: all playlists, `synced` marking the copied ones
     * - `server`: the address and login the watch streams with (Funnel), if set up
     */
    fun manifest(context: Context): String {
        val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val local = MusicRepository.loadSongs(context)
        val remote = RemoteLibrary.songs(context)
        val songs = if (settings.getBoolean("hideStreamingCopies", true)) Dedup.merge(local, remote).first else local + remote
        val byId = songs.associateBy { it.id }
        val phoneToServer = Dedup.serverCopies
        val store = LibraryStore(context)

        val chosen = playlistIds(context)
        val allPlaylists = store.loadPlaylists()
        val playlists = allPlaylists.filter { it.id in chosen }
        val allFavorites = store.loadFavorites().filter { it in byId }
        val allFavAlbums = store.loadFavoriteAlbums()
        val favorites = if (favoriteSongs(context)) allFavorites else emptyList()
        val albums = if (favoriteAlbums(context)) Sorting.albums(songs).filter { it.id in allFavAlbums } else emptyList()

        val wanted = LinkedHashSet<Long>()
        playlists.forEach { p -> p.songIds.forEach { if (it in byId) wanted += it } }
        wanted += favorites
        albums.forEach { a -> a.songs.forEach { wanted += it.id } }

        // The server id (and cover) of a song, for streaming: the song itself, or its server copy.
        fun serverTrack(id: Long): RemoteTrack? {
            val serverId = if (RemoteLibrary.isRemote(id)) id else phoneToServer[id] ?: return null
            return RemoteLibrary.track(context, serverId)
        }

        val songArr = JSONArray()
        val sent = HashSet<Long>()
        for (id in wanted) {
            val s = byId[id] ?: continue
            val src = sourceFor(context, id, phoneToServer) ?: continue
            val t = serverTrack(id)
            songArr.put(songJson(s, src.ext, t?.serverId, t?.coverArt, src.raw))
            sent += id
        }

        val config = RemoteLibrary.config(context)
        val serverUrl = watchServerUrl(context)
        val streaming = config != null && serverUrl.isNotBlank()
        val catalog = JSONArray()
        if (streaming) {
            for (s in songs) {
                if (s.id in sent) continue
                val t = serverTrack(s.id) ?: continue
                catalog.put(songJson(s, null, t.serverId, t.coverArt))
                sent += s.id
            }
        }

        fun groupsJson(groups: List<LinkGroup>) = JSONArray(groups.map { JSONArray(it.songIds) })
        val out = JSONObject()
            .put("songs", songArr)
            .put("catalog", catalog)
            .put("playlists", JSONArray(allPlaylists.mapNotNull { p ->
                val ids = p.songIds.filter { it in sent }
                if (ids.isEmpty()) return@mapNotNull null
                JSONObject().put("id", p.id).put("name", p.name).put("synced", p.id in chosen)
                    .put("songs", JSONArray(ids))
                    .put("groups", groupsJson(p.groups))
            }))
            .put("favorites", JSONArray(allFavorites.filter { it in sent }))
            .put("favoriteAlbums", JSONArray(allFavAlbums.toList()))
            .put("groups", groupsJson(store.loadGroups()))
            .put("smartShuffle", settings.getBoolean("smartShuffle", true))
            .put("cacheMb", watchCacheMb(context))
        if (streaming) {
            out.put("server", JSONObject()
                .put("url", serverUrl).put("u", config!!.user).put("t", config.token).put("s", config.salt))
        }
        return out.toString()
    }

    // ---- Sending ----

    /** What happened the last time the watch synced, for Settings → Watch. */
    fun lastEvent(context: Context): String? = prefs(context).getString("lastEvent", null)

    private fun note(context: Context, text: String) {
        if (text.startsWith("Couldn't")) com.linkedplayer.shared.DebugLog.warn("watch", text) else com.linkedplayer.shared.DebugLog.info("watch", text)
        val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date())
        prefs(context).edit().putString("lastEvent", "$time · $text").apply()
    }

    fun writeManifest(context: Context, out: OutputStream) {
        try {
            val json = manifest(context)
            Framing.send(json.toByteArray(Charsets.UTF_8), out)
            val count = runCatching { JSONObject(json).getJSONArray("songs").length() }.getOrDefault(0)
            note(context, "Watch asked for the list: ${songCount(count)}")
        } catch (e: Exception) {
            note(context, "Couldn't make the list for the watch: ${e.message ?: e.javaClass.simpleName}")
            Framing.fail(out, "The phone couldn't make the song list (${e.message ?: e.javaClass.simpleName}).")
        }
    }

    /** Sends one song's file: the server's MP3 320, or the phone's own file. */
    fun writeSong(context: Context, id: Long, out: OutputStream) {
        var conn: HttpURLConnection? = null
        try {
            val serverId = if (RemoteLibrary.isRemote(id)) id else Dedup.serverCopyOf(id)
            val quality = if (serverId != null && copyAsIs(RemoteLibrary.track(context, serverId))) StreamQuality.Original else StreamQuality.High
            val streamUri = serverId?.let { RemoteLibrary.streamUri(context, it, quality) }
            val input = if (streamUri != null) {
                val c = URL(streamUri.toString()).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                conn = c
                if (c.responseCode !in 200..299) throw IllegalStateException("Server said ${c.responseCode}")
                c.inputStream
            } else {
                val uri = if (RemoteLibrary.isRemote(id)) Downloads.localUri(context, id) else songUri(id)
                uri?.let { context.contentResolver.openInputStream(it) }
            } ?: throw IllegalStateException("Song not found")
            input.use { Framing.send(it, out) }
        } catch (e: Exception) {
            note(context, "Couldn't send a song to the watch: ${e.message ?: e.javaClass.simpleName}")
            Framing.fail(out, e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Asks the watch app to sync now (it also syncs whenever it's opened). */
    fun requestSync(context: Context, done: (Boolean) -> Unit = {}) = sendToWatch(context, SYNC_REQUEST_PATH, done)

    private fun sendToWatch(context: Context, path: String, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        thread { done(WearNodes.message(app, path)) }
    }
}
