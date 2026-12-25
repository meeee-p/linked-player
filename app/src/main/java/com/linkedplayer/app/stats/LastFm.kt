package com.linkedplayer.app.stats

import android.content.Context
import androidx.core.content.edit
import com.linkedplayer.app.common.md5
import com.linkedplayer.app.common.objects
import com.linkedplayer.app.common.query
import com.linkedplayer.app.common.text
import com.linkedplayer.app.common.webRequest
import com.linkedplayer.app.common.worked
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.app.server.Offline
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.ScrobbleRules
import java.io.IOException
import java.util.TreeMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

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

    /** Saves the session Last.fm answered with. Returns the username. */
    private fun signedIn(answer: JSONObject): String {
        val session = answer.getJSONObject("session")
        val name = session.getString("name")
        prefs.edit { putString("sk", session.getString("key")).putString("user", name) }
        return name
    }

    fun login(user: String, password: String): String =
        signedIn(call("auth.getMobileSession", mapOf("username" to user, "password" to password), withSession = false))

    // ---- Sign in through the Last.fm website (no password in the app) ----

    /** Step 1: a request token, valid for an hour. */
    fun requestToken(): String = call("auth.getToken", emptyMap(), withSession = false).getString("token")

    /** Step 2: the page where the user allows the app, in the browser. */
    fun authUrl(token: String): String = "https://www.last.fm/api/auth/?api_key=${LastFmConfig.API_KEY}&token=$token"

    /** Step 3: swaps the approved token for a session. Returns the username, or null if the user hasn't allowed access yet. */
    fun finishSignIn(token: String): String? = try {
        signedIn(call("auth.getSession", mapOf("token" to token), withSession = false))
    } catch (e: LastFmException) {
        if (e.code == 14) null else throw e
    }

    fun logout() = prefs.edit { remove("sk").remove("user") }

    /** For what may quietly fail (offline, say): nothing in the app depends on it. */
    private fun bestEffort(method: String, params: Map<String, String>) {
        if (!isLoggedIn) return
        try {
            call(method, params)
        } catch (e: LastFmException) {
            if (e.code == 9) logout()
        } catch (_: Exception) {
        }
    }

    /** Loves (or un-loves) a track on Last.fm. */
    fun love(artist: String, track: String, loved: Boolean) =
        bestEffort(if (loved) "track.love" else "track.unlove", mapOf("artist" to artist, "track" to track))

    fun updateNowPlaying(t: ScrobbleTrack) = bestEffort("track.updateNowPlaying", buildMap {
        put("artist", t.artist)
        put("track", t.track)
        if (t.album.isNotBlank()) put("album", t.album)
        if (t.durationSec > 0) put("duration", "${t.durationSec}")
    })

    // ---- Scrobbling ----

    fun queueScrobble(t: ScrobbleTrack) {
        synchronized(LOCK) {
            val arr = readQueue()
            arr.put(
                JSONObject()
                    .put("artist", t.artist).put("track", t.track).put("album", t.album)
                    .put("dur", t.durationSec).put("ts", t.timestamp)
            )
            prefs.edit(commit = true) { putString("queue", arr.toString()) }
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
        for ((i, item) in oneOrMore(answer.optJSONObject("scrobbles"), "scrobble").withIndex()) {
            val code = item.optJSONObject("ignoredMessage")?.optString("code")?.toIntOrNull() ?: 0
            if (code == 0 || i >= queue.length()) continue
            val o = queue.getJSONObject(i)
            DebugLog.warn("lastfm", "Last.fm ignored \"${o.optString("track")}\" by ${o.optString("artist")}: ${ScrobbleRules.ignoredReason(code)}")
        }
    }

    private fun dropFirst(queue: JSONArray, n: Int) {
        val rest = JSONArray()
        for (i in n until queue.length()) rest.put(queue.getJSONObject(i))
        prefs.edit(commit = true) { putString("queue", rest.toString()) }
    }

    private fun readQueue(): JSONArray = runCatching { JSONArray(prefs.getString("queue", "[]")) }.getOrElse { JSONArray() }

    // ---- Reading what's on Last.fm ----

    data class TrackCount(val artist: String, val title: String, val plays: Int)
    data class RecentPlay(val artist: String, val title: String, val time: Long)

    /** One page of a list of the user's. */
    private class Page(val tracks: List<JSONObject>, val pages: Int)

    private fun page(method: String, container: String, page: Int, vararg params: Pair<String, String>): Page {
        val user = username ?: throw LastFmException(9, "Not logged in")
        val all = listOf("method" to method, "format" to "json", "user" to user, "api_key" to LastFmConfig.API_KEY, "page" to "$page") + params
        val list = request("$API_URL?${query(all)}", readMs = 30_000).optJSONObject(container)
        return Page(oneOrMore(list, "track"), list?.optJSONObject("@attr")?.optString("totalPages")?.toIntOrNull() ?: 1)
    }

    /** Last.fm gives a list of one as just that one. */
    private fun oneOrMore(o: JSONObject?, name: String): List<JSONObject> = o?.optJSONArray(name)?.objects() ?: listOfNotNull(o?.optJSONObject(name))

    /** The tracks of page after page, read as they're asked for. */
    private fun tracks(method: String, container: String, maxPages: Int, vararg params: Pair<String, String>): Sequence<JSONObject> = sequence {
        var n = 0
        do {
            val page = page(method, container, ++n, *params)
            yieldAll(page.tracks)
        } while (n < page.pages && n < maxPages)
    }

    private fun artistOf(track: JSONObject): String = track.optJSONObject("artist")?.let { it.text("name") ?: it.optString("#text") }.orEmpty()

    /** When a track was played, in seconds; null for the one playing now. */
    private fun timeOf(track: JSONObject): Long? = track.optJSONObject("date")?.optString("uts")?.toLongOrNull()

    /** All-time play counts for every track the user has scrobbled (up to 20,000 tracks). */
    fun topTracks(): List<TrackCount> = tracks("user.gettoptracks", "toptracks", 20, "period" to "overall", "limit" to "1000")
        .map { TrackCount(artistOf(it), it.optString("name"), it.optString("playcount").toIntOrNull() ?: 0) }
        .filter { it.artist.isNotBlank() && it.plays > 0 }.toList()

    /** The most recent plays (about 2,000), newest first, with times in seconds. */
    fun recentTracks(): List<RecentPlay> = tracks("user.getrecenttracks", "recenttracks", 10, "limit" to "200")
        .mapNotNull { t -> timeOf(t)?.let { RecentPlay(artistOf(t), t.optString("name"), it) } }.toList()

    /** All tracks the logged-in user has loved, as (artist, title). */
    fun lovedTracks(): List<Pair<String, String>> = tracks("user.getlovedtracks", "lovedtracks", 50, "limit" to "1000")
        .map { artistOf(it) to it.optString("name") }
        .filter { (artist, title) -> artist.isNotBlank() && title.isNotBlank() }.toList()

    /**
     * Every scrobble since [fromSec] (0 = all of them), for [ScrobbleHistory]. Blocks. Reads 200 a
     * request, 4 requests at a time (well within Last.fm's limit), up to the moment it started, so
     * new scrobbles arriving meanwhile don't shift the pages. Reports (pages done, pages) to [progress].
     */
    fun scrobblesSince(fromSec: Long, progress: (Int, Int) -> Unit): List<ScrobbleHistory.Scrobble> {
        val range = listOfNotNull("limit" to "200", ("from" to "$fromSec").takeIf { fromSec > 0 }, "to" to "${System.currentTimeMillis() / 1000}").toTypedArray()
        fun read(n: Int): Page {
            var problem: Exception? = null
            repeat(3) { attempt ->
                try {
                    return page("user.getrecenttracks", "recenttracks", n, *range)
                } catch (e: Exception) {
                    if (e is LastFmException && e.code !in TRY_AGAIN) throw e
                    problem = e
                }
                Thread.sleep(1_500L * (attempt + 1))
            }
            throw problem!!
        }
        fun scrobbles(page: Page) = page.tracks.mapNotNull { t ->
            timeOf(t)?.let { ScrobbleHistory.Scrobble(it, artistOf(t), t.optString("name"), t.optJSONObject("album")?.optString("#text").orEmpty()) }
        }

        progress(0, 1)
        val first = read(1)
        val done = AtomicInteger(1)
        progress(1, first.pages)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val rest = (2..first.pages).map { n -> pool.submit<List<ScrobbleHistory.Scrobble>> { scrobbles(read(n)).also { progress(done.incrementAndGet(), first.pages) } } }
            return scrobbles(first) + rest.flatMap { it.get() }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            pool.shutdownNow()
        }
    }

    // ---- Requests ----

    private fun call(method: String, params: Map<String, String>, withSession: Boolean = true): JSONObject {
        val all = TreeMap(params)
        all["method"] = method
        all["api_key"] = LastFmConfig.API_KEY
        if (withSession) all["sk"] = sessionKey ?: throw LastFmException(9, "Not logged in")
        all["api_sig"] = md5(all.entries.joinToString("") { it.key + it.value } + LastFmConfig.API_SECRET)
        all["format"] = "json"
        return request(API_URL, query(all.toList()))
    }

    /** Sends a request (a POST with a [form]) and reads Last.fm's JSON answer, throwing its errors. */
    private fun request(url: String, form: String? = null, readMs: Int = 15_000): JSONObject = webRequest(url, form, readMs = readMs) { answer ->
        val text = if (answer.worked) answer.text() else answer.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val json = JSONObject(text.ifBlank { "{}" })
        if (json.has("error")) throw LastFmException(json.optInt("error"), json.optString("message", "Last.fm error"))
        if (!answer.worked) throw IOException("HTTP ${answer.responseCode}")
        json
    }

    companion object {
        private const val API_URL = "https://ws.audioscrobbler.com/2.0/"
        private val LOCK = Any()
        /** Too fast (29), or "try again" (8, 16). */
        private val TRY_AGAIN = setOf(8, 16, 29)

        private fun settings(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        /** "Love favorites on Last.fm". */
        fun lovesFavorites(context: Context): Boolean = settings(context).getBoolean("loveOnLastFm", true)
        fun setLovesFavorites(context: Context, on: Boolean) = settings(context).edit { putBoolean("loveOnLastFm", on) }

        /**
         * Loves (or unloves) [song] on Last.fm when "Love favorites on Last.fm" is on and you're
         * signed in. The one place favorites reach Last.fm: the phone's star, the watch's, and the
         * watch remote. Any thread; the request runs in the background.
         */
        fun loveIfWanted(context: Context, song: Song, loved: Boolean) {
            if (!lovesFavorites(context) || song.artist == UNKNOWN_ARTIST || song.title.isBlank()) return
            val lastFm = LastFm(context)
            if (lastFm.isLoggedIn) thread(name = "lastfm-love") { lastFm.love(song.artist, song.title, loved) }
        }
    }
}
