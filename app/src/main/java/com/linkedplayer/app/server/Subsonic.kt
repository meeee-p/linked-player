package com.linkedplayer.app.server

import com.linkedplayer.app.common.md5
import com.linkedplayer.app.common.objects
import com.linkedplayer.app.common.query
import com.linkedplayer.app.common.text
import com.linkedplayer.app.common.webRequest
import com.linkedplayer.app.common.worked
import com.linkedplayer.shared.NavidromeMirror
import java.io.IOException
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Subsonic music server (Navidrome, Gonic, Airsonic, …) and the login to it. The password itself
 * is never kept: Subsonic accepts [token], md5(password + [salt]).
 *
 * Everything here blocks, and throws an IOException with a message that can be shown.
 */
data class Subsonic(val baseUrl: String, val user: String, val salt: String, val token: String) {
    /** Which library this is: the same for every login to it. */
    val key: String get() = "$baseUrl|$user"

    /** A server's address for [method], with the login in it. */
    fun url(method: String, vararg params: Pair<String, String>): String =
        "$baseUrl/rest/$method?" + query(params.toList() + listOf("u" to user, "t" to token, "s" to salt, "v" to "1.16.1", "c" to "LinkedPlayer"))

    private fun get(method: String, vararg params: Pair<String, String>): JSONObject = call(url(method, "f" to "json", *params))

    /** [params] go in a form instead of the address (OpenSubsonic "formPost"): for values too long for one, like the sync data. */
    private fun post(method: String, params: List<Pair<String, String>>): JSONObject = call(url(method, "f" to "json"), query(params))

    private fun call(url: String, form: String? = null): JSONObject {
        val (code, text) = try {
            webRequest(url, form, readMs = 60_000) { it.responseCode to if (it.worked) it.text() else "" }
        } catch (e: IOException) {
            throw IOException("Couldn't reach the server. Check the address and that it's running.", e)
        }
        if (code !in 200..299) throw IOException("The server answered with error $code. Check the address.")
        val answer = runCatching { JSONObject(text).getJSONObject("subsonic-response") }
            .getOrElse { throw IOException("That address isn't a Subsonic music server.") }
        if (answer.optString("status") != "ok") {
            val error = answer.optJSONObject("error")
            throw IOException(if (error?.optInt("code") in 40..41) "Wrong username or password." else error?.optString("message") ?: "The server returned an error.")
        }
        return answer
    }

    /** Throws if the server can't be reached or the login is wrong. */
    fun ping() { get("ping") }

    /** Whether the server answers at all (also when it turns the login down). Gives up sooner than other requests. */
    fun answers(): Boolean = runCatching {
        webRequest(url("ping", "f" to "json"), connectMs = 8_000, readMs = 8_000) { it.worked && "subsonic-response" in it.text() }
    }.getOrDefault(false)

    // ---- How it's doing (Server tab) ----

    /** What the server says about itself: its software and version, songs and folders, last scan. */
    data class Status(
        val software: String, val version: String, val apiVersion: String,
        val songs: Int, val folders: Int, val lastScan: Long, val scanning: Boolean, val pingMs: Long,
    )

    fun status(): Status {
        val started = System.currentTimeMillis()
        val ping = get("ping")
        val pingMs = System.currentTimeMillis() - started
        val scan = runCatching { get("getScanStatus").optJSONObject("scanStatus") }.getOrNull() ?: JSONObject()
        return Status(
            software = ping.optString("type").replaceFirstChar { it.uppercase() }.ifBlank { "Subsonic server" },
            version = ping.optString("serverVersion"), apiVersion = ping.optString("version"),
            songs = scan.optInt("count"), folders = scan.optInt("folderCount"),
            lastScan = seconds(scan.optString("lastScan")) * 1000, scanning = scan.optBoolean("scanning"), pingMs = pingMs,
        )
    }

    /** Asks the server to look for new and changed music (Navidrome: admin users only). */
    fun startScan() {
        try {
            get("startScan")
        } catch (e: IOException) {
            throw IOException("The server didn't start a scan. On Navidrome only admin users can (${e.message})")
        }
    }

    // ---- Songs ----

    /** Every song on the server, as it describes them. */
    fun allSongs(): List<JSONObject> {
        // An empty search returns everything on Navidrome and most servers. Otherwise: album by album.
        val found = pages { offset ->
            get("search3", "query" to "", "songCount" to "$PAGE", "songOffset" to "$offset", "artistCount" to "0", "albumCount" to "0")
                .optJSONObject("searchResult3")?.optJSONArray("song")
        }
        return found.ifEmpty {
            pages { offset -> get("getAlbumList2", "type" to "alphabeticalByName", "size" to "$PAGE", "offset" to "$offset").optJSONObject("albumList2")?.optJSONArray("album") }
                .flatMap { get("getAlbum", "id" to it.optString("id")).optJSONObject("album")?.optJSONArray("song").objects() }
        }
    }

    private fun pages(page: (Int) -> JSONArray?): List<JSONObject> {
        val all = ArrayList<JSONObject>()
        do {
            val got = page(all.size).objects()
            all += got
        } while (got.size >= PAGE)
        return all
    }

    /** Songs like the song [id], from the server's similar-music lookup (Navidrome asks Last.fm): their ids. */
    fun similarSongs(id: String, count: Int = 60): List<String> =
        get("getSimilarSongs", "id" to id, "count" to "$count").optJSONObject("similarSongs")?.optJSONArray("song").objects().mapNotNull { it.text("id") }

    /** A song's title, artist and album, or null if the server doesn't know [id]. */
    fun songName(id: String): Triple<String, String, String>? = runCatching {
        val song = get("getSong", "id" to id).getJSONObject("song")
        song.text("title")?.let { Triple(it, song.optString("artist"), song.optString("album")) }
    }.getOrNull()

    // ---- Playlists ----

    /** This user's own playlists. */
    fun ownPlaylists(): List<NavidromeMirror.ServerPlaylist> = ownPlaylistsRaw().map { NavidromeMirror.ServerPlaylist(it.optString("id"), it.optString("name"), it.optString("comment"), it.optInt("songCount")) }

    private fun ownPlaylistsRaw() = get("getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist").objects().filter { it.optString("owner", user) == user }

    private fun update(id: String, vararg changes: Pair<String, String>) { post("updatePlaylist", listOf("playlistId" to id, *changes)) }

    private fun create(name: String, songs: List<String> = emptyList()): String? =
        post("createPlaylist", listOf("name" to name) + songs.map { "songId" to it }).optJSONObject("playlist")?.text("id")

    fun renamePlaylist(id: String, name: String) = update(id, "name" to name)

    fun deletePlaylist(id: String) { get("deletePlaylist", "id" to id) }

    // Hidden playlists keep the app's own data (sync, its daily copies, Last.fm history): their
    // description is the data, and they have no songs.

    /** The hidden playlists whose names start with [prefix]: name → id. */
    fun hiddenPlaylists(prefix: String): Map<String, String> {
        val all = ownPlaylists()
        if (baseUrl !in renamed) {
            // Made before the app was renamed ("Inorder Player …"): they get the new name once.
            val old = all.filter { it.name.startsWith(OLD_NAME) }
            for (p in old) {
                val name = NEW_NAME + p.name.removePrefix(OLD_NAME)
                if (all.none { it.name == name }) runCatching { renamePlaylist(p.id, name) }
            }
            renamed += baseUrl
            if (old.isNotEmpty()) return hiddenPlaylists(prefix)
        }
        return all.filter { it.name.startsWith(prefix) }.asReversed().associate { it.name to it.id } // (the first of a name counts)
    }

    /** The data in a hidden playlist. (The list of playlists may shorten it, so this asks for the playlist itself.) */
    fun hiddenText(id: String): String = get("getPlaylist", "id" to id).optJSONObject("playlist")?.optString("comment").orEmpty()

    /** Puts [text] in the hidden playlist [id], making it (named [name]) if that's null. Returns its id. */
    fun writeHidden(id: String?, name: String, text: String): String {
        val playlist = id ?: create(name) ?: hiddenPlaylists(name)[name] ?: throw IOException("The server didn't make the playlist “$name”.")
        update(playlist, "comment" to text, "public" to "false")
        return playlist
    }

    // ---- Copy to Navidrome (see NavidromeMirror in :core) ----

    /** What's starred on the server now: song ids, album ids. */
    fun starred(): Pair<Set<String>, Set<String>> {
        val all = get("getStarred2").optJSONObject("starred2") ?: JSONObject()
        fun ids(of: String) = all.optJSONArray(of).objects().mapNotNull { it.text("id") }.toSet()
        return ids("song") to ids("album")
    }

    /** Stars ([on]) or unstars songs and albums, 100 at a time. */
    fun setStars(songs: List<String>, albums: List<String>, on: Boolean) =
        (songs.map { "id" to it } + albums.map { "albumId" to it }).chunked(100).forEach { post(if (on) "star" else "unstar", it) }

    /** Gives a copied playlist its songs (making it first if it isn't on the server yet). */
    fun writeCopiedPlaylist(copy: NavidromeMirror.Write) {
        val id = copy.serverId
        if (id != null) {
            post("createPlaylist", listOf("playlistId" to id) + copy.songs.map { "songId" to it })
        } else {
            val made = create(copy.name, copy.songs) ?: throw IOException("The server didn't make the playlist “${copy.name}”.")
            update(made, "comment" to NavidromeMirror.MARK + copy.appId, "public" to "false")
        }
    }

    companion object {
        private const val PAGE = 500
        private const val OLD_NAME = "Inorder Player "
        private const val NEW_NAME = "Linked Player "
        /** Servers whose old hidden playlists have their new names. */
        private val renamed = Collections.synchronizedSet(HashSet<String>())

        /** The server at [address] (as typed), logging in with [password]. */
        fun of(address: String, user: String, password: String): Subsonic {
            val url = address.trim().trimEnd('/').let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
            val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            return Subsonic(url, user.trim(), salt, md5(password + salt))
        }

        /** A server's date in epoch seconds, or 0: "2024-05-01T10:20:30.123456789Z", with or without the fraction and the time zone (then it's UTC). */
        fun seconds(date: String): Long =
            runCatching { OffsetDateTime.parse(date).toEpochSecond() }
                .recoverCatching { LocalDateTime.parse(date).toEpochSecond(ZoneOffset.UTC) }.getOrDefault(0L)
    }
}
