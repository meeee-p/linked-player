package com.linkedplayer.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.ScrobbleRules
import java.security.MessageDigest
import java.util.TreeMap

data class ScrobbleTrack(
    val artist: String,
    val track: String,
    val album: String,
    val durationSec: Long,
    val timestamp: Long,
)

class LastFmException(val code: Int, message: String) : Exception(message)

/**
 * Minimal Last.fm client. All network methods block: call them off the main thread.
 * Scrobbles are saved to a queue first, so they're sent later if you're offline.
 */
class LastFm(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lastfm", Context.MODE_PRIVATE)

    val isConfigured: Boolean
        get() = LastFmConfig.API_KEY.isNotBlank() && LastFmConfig.API_SECRET.isNotBlank()

    val sessionKey: String? get() = prefs.getString("sk", null)
    val username: String? get() = prefs.getString("user", null)
    val isLoggedIn: Boolean get() = isConfigured && sessionKey != null

    fun login(user: String, password: String): String {
        val res = call(
            "auth.getMobileSession",
            mapOf("username" to user, "password" to password),
            withSession = false,
        )
        val session = res.getJSONObject("session")
        val name = session.getString("name")
        prefs.edit().putString("sk", session.getString("key")).putString("user", name).apply()
        return name
    }

    // ---- Sign in through the Last.fm website (no password in the app) ----

    /** Step 1: a request token, valid for an hour. */
    fun requestToken(): String = call("auth.getToken", emptyMap(), withSession = false).getString("token")

    /** Step 2: the page where the user allows the app, in the browser. */
    fun authUrl(token: String): String =
        "https://www.last.fm/api/auth/?api_key=${LastFmConfig.API_KEY}&token=$token"

    /**
     * Step 3: swaps the approved token for a session. Returns the username, or null if the user
     * hasn't allowed access yet.
     */
    fun finishSignIn(token: String): String? {
        val res = try {
            call("auth.getSession", mapOf("token" to token), withSession = false)
        } catch (e: LastFmException) {
            if (e.code == 14) return null // not authorized yet
            throw e
        }
        val session = res.getJSONObject("session")
        val name = session.getString("name")
        prefs.edit().putString("sk", session.getString("key")).putString("user", name).apply()
        return name
    }

    /** Loves (or un-loves) a track on Last.fm. Best effort; blocks, so call off the main thread. */
    fun love(artist: String, track: String, loved: Boolean) {
        if (!isLoggedIn) return
        try {
            call(if (loved) "track.love" else "track.unlove", mapOf("artist" to artist, "track" to track))
        } catch (e: LastFmException) {
            if (e.code == 9) logout()
        } catch (e: Exception) {
            // Offline: skip. Favorites in the app still change.
        }
    }

    fun logout() {
        prefs.edit().remove("sk").remove("user").apply()
    }

    fun updateNowPlaying(t: ScrobbleTrack) {
        if (!isLoggedIn) return
        val params = mutableMapOf("artist" to t.artist, "track" to t.track)
        if (t.album.isNotBlank()) params["album"] = t.album
        if (t.durationSec > 0) params["duration"] = t.durationSec.toString()
        try {
            call("track.updateNowPlaying", params)
        } catch (e: LastFmException) {
            if (e.code == 9) logout()
        } catch (e: Exception) {
            // Now playing is best effort.
        }
    }

    fun queueScrobble(t: ScrobbleTrack) {
        synchronized(LOCK) {
            val arr = readQueue()
            arr.put(
                JSONObject()
                    .put("artist", t.artist).put("track", t.track).put("album", t.album)
                    .put("dur", t.durationSec).put("ts", t.timestamp)
            )
            prefs.edit().putString("queue", arr.toString()).commit()
        }
    }

    fun pendingCount(): Int = synchronized(LOCK) { readQueue().length() }

    /**
     * Sends queued scrobbles in batches of up to 50. Returns an error message, or null if all went
     * well. What happens on a Last.fm error is the shared rule ([ScrobbleRules], same in every app).
     */
    fun flush(): String? {
        if (!isLoggedIn) return null
        synchronized(LOCK) {
            var singles = 0 // after a batch with a bad scrobble in it: sent one at a time, to find it
            var dropped: String? = null
            while (true) {
                val queue = readQueue()
                if (queue.length() == 0) return dropped
                val batchSize = minOf(if (singles > 0) 1 else ScrobbleRules.BATCH, queue.length())
                val params = mutableMapOf<String, String>()
                for (i in 0 until batchSize) {
                    val o = queue.getJSONObject(i)
                    params["artist[$i]"] = o.getString("artist")
                    params["track[$i]"] = o.getString("track")
                    params["timestamp[$i]"] = o.getLong("ts").toString()
                    val album = o.optString("album")
                    if (album.isNotBlank()) params["album[$i]"] = album
                    val dur = o.optLong("dur")
                    if (dur > 0) params["duration[$i]"] = dur.toString()
                }
                try {
                    val answer = call("track.scrobble", params)
                    logIgnored(answer, queue)
                    dropFirst(queue, batchSize)
                    DebugLog.info("lastfm", "Sent $batchSize scrobbles")
                } catch (e: LastFmException) {
                    DebugLog.warn("lastfm", "Scrobbling failed (Last.fm error ${e.code}: ${e.message})")
                    when (ScrobbleRules.step(e.code, batchSize)) {
                        ScrobbleRules.Step.SIGN_OUT -> { logout(); return ScrobbleRules.message(e.code) }
                        ScrobbleRules.Step.WAIT -> return ScrobbleRules.message(e.code)
                        ScrobbleRules.Step.ONE_BY_ONE -> { singles = batchSize; continue }
                        ScrobbleRules.Step.DROP -> {
                            val o = queue.getJSONObject(0)
                            DebugLog.warn("lastfm", "Dropped the scrobble of \"${o.optString("track")}\" by ${o.optString("artist")} (Last.fm error ${e.code})")
                            dropFirst(queue, 1)
                            dropped = ScrobbleRules.message(e.code)
                        }
                    }
                } catch (e: Exception) {
                    DebugLog.info("lastfm", "Scrobbles wait: no connection (${e.javaClass.simpleName})")
                    return "Offline, will retry later."
                }
                if (singles > 0) singles--
            }
        }
    }

    /** Logs the scrobbles Last.fm accepted but ignored (`scrobbles.scrobble[].ignoredMessage`). */
    private fun logIgnored(answer: JSONObject, queue: JSONArray) {
        val scrobbles = answer.optJSONObject("scrobbles") ?: return
        val items = scrobbles.optJSONArray("scrobble") ?: scrobbles.optJSONObject("scrobble")?.let { JSONArray().put(it) } ?: return
        for (i in 0 until items.length()) {
            val code = items.optJSONObject(i)?.optJSONObject("ignoredMessage")?.optString("code")?.toIntOrNull() ?: 0
            if (code == 0 || i >= queue.length()) continue
            val o = queue.getJSONObject(i)
            DebugLog.warn("lastfm", "Last.fm ignored \"${o.optString("track")}\" by ${o.optString("artist")}: ${ScrobbleRules.ignoredReason(code)}")
        }
    }

    private fun dropFirst(queue: JSONArray, n: Int) {
        val rest = JSONArray()
        for (i in n until queue.length()) rest.put(queue.getJSONObject(i))
        prefs.edit().putString("queue", rest.toString()).commit()
    }

    private fun readQueue(): JSONArray = try {
        JSONArray(prefs.getString("queue", "[]") ?: "[]")
    } catch (e: Exception) {
        JSONArray()
    }

    /** One played track from Last.fm. */
    data class TrackCount(val artist: String, val title: String, val plays: Int)
    data class RecentPlay(val artist: String, val title: String, val time: Long)

    /** Reads a public user method with GET. Blocks. */
    private fun getUserMethod(method: String, page: Int, extra: String = ""): JSONObject {
        val user = username ?: throw LastFmException(9, "Not logged in")
        val url = API_URL + "?method=" + method + "&format=json&user=" + enc(user) +
            "&api_key=" + enc(LastFmConfig.API_KEY) + "&page=" + page + extra
        return request(URL(url).openConnection() as HttpURLConnection, readTimeoutMs = 30_000)
    }

    private fun tracksOf(container: JSONObject?): JSONArray =
        container?.optJSONArray("track") ?: container?.optJSONObject("track")?.let { JSONArray().put(it) } ?: JSONArray()

    private fun artistName(track: JSONObject): String =
        track.optJSONObject("artist")?.let { it.optString("name").ifBlank { it.optString("#text") } }.orEmpty()

    /** All-time play counts for every track the user has scrobbled (up to 20,000 tracks). */
    fun topTracks(): List<TrackCount> {
        val out = ArrayList<TrackCount>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && page <= 20) {
            val top = getUserMethod("user.gettoptracks", page, "&period=overall&limit=1000").optJSONObject("toptracks") ?: break
            totalPages = top.optJSONObject("@attr")?.optString("totalPages")?.toIntOrNull() ?: 1
            val tracks = tracksOf(top)
            for (i in 0 until tracks.length()) {
                val t = tracks.getJSONObject(i)
                val plays = t.optString("playcount").toIntOrNull() ?: 0
                val artist = artistName(t)
                if (artist.isNotBlank() && plays > 0) out.add(TrackCount(artist, t.optString("name"), plays))
            }
            page++
        }
        return out
    }

    /** The most recent plays (up to [maxPlays]), newest first, with times in seconds. */
    fun recentTracks(maxPlays: Int = 2000): List<RecentPlay> {
        val out = ArrayList<RecentPlay>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && out.size < maxPlays) {
            val recent = getUserMethod("user.getrecenttracks", page, "&limit=200").optJSONObject("recenttracks") ?: break
            totalPages = recent.optJSONObject("@attr")?.optString("totalPages")?.toIntOrNull() ?: 1
            val tracks = tracksOf(recent)
            for (i in 0 until tracks.length()) {
                val t = tracks.getJSONObject(i)
                val time = t.optJSONObject("date")?.optString("uts")?.toLongOrNull() ?: continue // skip "now playing"
                out.add(RecentPlay(artistName(t), t.optString("name"), time))
            }
            page++
        }
        return out
    }

    /**
     * Every scrobble since [fromSec] (0 = all of them), for [ScrobbleHistory]. Blocks. Reads 200 a
     * request, 4 requests at a time (well within Last.fm's limit), up to the moment it started, so
     * new scrobbles arriving meanwhile don't shift the pages. Reports (pages done, pages) to [progress].
     */
    fun scrobblesSince(fromSec: Long, progress: (Int, Int) -> Unit): List<ScrobbleHistory.Scrobble> {
        val range = (if (fromSec > 0) "&from=$fromSec" else "") + "&to=${System.currentTimeMillis() / 1000}"
        fun page(n: Int): JSONObject? {
            var lastError: Exception? = null
            repeat(3) { attempt ->
                try {
                    return getUserMethod("user.getrecenttracks", n, "&limit=200$range").optJSONObject("recenttracks")
                } catch (e: LastFmException) {
                    if (e.code != 29 && e.code != 8 && e.code != 16) throw e // 29 = too fast, 8/16 = try again
                    lastError = e
                } catch (e: Exception) {
                    lastError = e
                }
                Thread.sleep(1_500L * (attempt + 1))
            }
            throw lastError ?: IOException("Last.fm didn't answer")
        }
        fun parse(recent: JSONObject?, into: MutableList<ScrobbleHistory.Scrobble>) {
            val tracks = tracksOf(recent)
            for (i in 0 until tracks.length()) {
                val t = tracks.getJSONObject(i)
                val time = t.optJSONObject("date")?.optString("uts")?.toLongOrNull() ?: continue // skip "now playing"
                val album = t.optJSONObject("album")?.optString("#text").orEmpty()
                into.add(ScrobbleHistory.Scrobble(time, artistName(t), t.optString("name"), album))
            }
        }

        progress(0, 1)
        val first = page(1) ?: return emptyList()
        val totalPages = first.optJSONObject("@attr")?.optString("totalPages")?.toIntOrNull() ?: 1
        val pages = arrayOfNulls<List<ScrobbleHistory.Scrobble>>(totalPages + 1)
        pages[1] = ArrayList<ScrobbleHistory.Scrobble>().also { parse(first, it) }
        val done = java.util.concurrent.atomic.AtomicInteger(1)
        progress(1, totalPages)
        if (totalPages > 1) {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
            try {
                val futures = (2..totalPages).map { n ->
                    pool.submit {
                        val list = ArrayList<ScrobbleHistory.Scrobble>(200)
                        parse(page(n), list)
                        pages[n] = list
                        progress(done.incrementAndGet(), totalPages)
                    }
                }
                futures.forEach { f ->
                    try {
                        f.get()
                    } catch (e: java.util.concurrent.ExecutionException) {
                        throw (e.cause as? Exception) ?: e
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        }
        val out = ArrayList<ScrobbleHistory.Scrobble>(totalPages * 200)
        for (n in 1..totalPages) pages[n]?.let { out.addAll(it) }
        return out
    }

    /** All tracks the logged-in user has loved, as (artist, title). Blocks; call off the main thread. */
    fun lovedTracks(): List<Pair<String, String>> {
        if (username == null) return emptyList()
        val result = ArrayList<Pair<String, String>>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && page <= 50) {
            val json = getUserMethod("user.getlovedtracks", page, "&limit=1000")
            val loved = json.optJSONObject("lovedtracks") ?: break
            totalPages = loved.optJSONObject("@attr")?.optString("totalPages")?.toIntOrNull() ?: 1
            val tracks = tracksOf(loved)
            for (i in 0 until tracks.length()) {
                val t = tracks.getJSONObject(i)
                val artist = artistName(t)
                val title = t.optString("name")
                if (artist.isNotBlank() && title.isNotBlank()) result.add(artist to title)
            }
            page++
        }
        return result
    }

    private fun call(method: String, params: Map<String, String>, withSession: Boolean = true): JSONObject {
        val all = TreeMap<String, String>(params)
        all["method"] = method
        all["api_key"] = LastFmConfig.API_KEY
        if (withSession) all["sk"] = sessionKey ?: throw LastFmException(9, "Not logged in")
        val sigBase = all.entries.joinToString("") { it.key + it.value } + LastFmConfig.API_SECRET
        all["api_sig"] = md5(sigBase)
        all["format"] = "json"

        val body = all.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        return request(URL(API_URL).openConnection() as HttpURLConnection, postBody = body)
    }

    /** Sends a request (a POST when [postBody] is given) and reads Last.fm's JSON answer, throwing its errors. */
    private fun request(conn: HttpURLConnection, postBody: String? = null, readTimeoutMs: Int = 15_000): JSONObject {
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", "LinkedPlayer/1.0 (Android)")
            if (postBody != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                conn.outputStream.use { it.write(postBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val json = JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty().ifBlank { "{}" })
            if (json.has("error")) throw LastFmException(json.optInt("error"), json.optString("message", "Last.fm error"))
            if (code !in 200..299) throw IOException("HTTP $code")
            return json
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /**
         * Loves (or unloves) [song] on Last.fm when "Love favorites on Last.fm" is on and you're
         * signed in. The one place favorites reach Last.fm: the phone's star, the watch's, and the
         * watch remote. Any thread; the request runs in the background.
         */
        fun loveIfWanted(context: Context, song: Song, loved: Boolean) {
            val app = context.applicationContext
            if (!app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("loveOnLastFm", true)) return
            if (song.artist == UNKNOWN_ARTIST || song.title.isBlank()) return
            val lastFm = LastFm(app)
            if (!lastFm.isLoggedIn) return
            kotlin.concurrent.thread(name = "lastfm-love") { runCatching { lastFm.love(song.artist, song.title, loved) } }
        }

        private const val API_URL = "https://ws.audioscrobbler.com/2.0/"
        private val LOCK = Any()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        private fun md5(s: String): String =
            MessageDigest.getInstance("MD5")
                .digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
