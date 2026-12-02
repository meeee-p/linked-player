package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.shared.HistoryItem
import com.linkedplayer.shared.HistoryPart
import com.linkedplayer.shared.HistoryShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.awt.Desktop
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** A Last.fm scrobble (seconds). */
@Serializable
data class Scrobble(val time: Long, val artist: String, val title: String, val album: String)

/**
 * Last.fm: sign-in in the browser (no password typed into the app), scrobbling with a queue that
 * waits while offline, now playing, love, and the listening history for Stats (shared with the
 * other devices through the server, so it's only imported once). Same rules as the phones.
 */
object LastFm {
    private const val API = "https://ws.audioscrobbler.com/2.0/"
    private val key = BuildInfo.LASTFM_API_KEY
    private val secret = BuildInfo.LASTFM_API_SECRET

    val isConfigured get() = key.isNotBlank() && secret.isNotBlank()
    var user by mutableStateOf(Prefs.string("lastfmUser"))
        private set
    private var session: String? = Prefs.string("lastfmSession")
    val signedIn get() = isConfigured && session != null && user != null

    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var loveFavorites by mutableStateOf(Prefs.bool("lastfmLove", true))
        private set
    fun changeLoveFavorites(on: Boolean) { loveFavorites = on; Prefs.set("lastfmLove", on) }

    @Serializable
    private data class Pending(val artist: String, val track: String, val album: String, val duration: Long, val timestamp: Long)
    private var queue: List<Pending> = Files.load(ListSerializer(Pending.serializer()), "scrobble_queue.json") ?: emptyList()
    var pendingCount by mutableStateOf(queue.size)
        private set

    // History
    var historyCount by mutableStateOf(Prefs.long("lastfmHistoryCount", 0).toInt())
        private set
    var historyUpdated by mutableStateOf(Prefs.long("lastfmHistoryUpdated", 0))
        private set
    var historyBusy by mutableStateOf(false)
        private set
    var historyStatus by mutableStateOf<String?>(null)
        private set
    var historyVersion by mutableStateOf(0)
        private set

    // ---------------- Requests ----------------

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun sign(p: Map<String, String>) = Subsonic.md5(p.keys.sorted().joinToString("") { it + p[it] } + secret)

    private suspend fun post(method: String, params: Map<String, String>, withSession: Boolean = true): JsonObject {
        val p = params.toMutableMap()
        p["method"] = method
        p["api_key"] = key
        if (withSession) p["sk"] = session ?: throw ServerError("Not signed in to Last.fm.")
        p["api_sig"] = sign(p)
        p["format"] = "json"
        val body = p.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        return send(HttpRequest.newBuilder(URI(API)).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build())
    }

    private suspend fun get(method: String, params: Map<String, String>): JsonObject {
        val q = (mapOf("method" to method, "api_key" to key, "format" to "json") + params).entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        return send(HttpRequest.newBuilder(URI("$API?$q")).timeout(Duration.ofSeconds(30)).GET().build())
    }

    private suspend fun send(req: HttpRequest): JsonObject {
        val res = Subsonic.http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).await()
        val json = runCatching { Files.json.parseToJsonElement(res.body()).jsonObject }.getOrNull() ?: throw ServerError("Last.fm sent something unexpected.")
        val code = json.int("error")
        if (code != 0) {
            if (code == 9) signOut()
            throw ServerError(json.str("message").ifBlank { "Last.fm error $code" })
        }
        return json
    }

    // ---------------- Signing in ----------------

    /** Opens Last.fm's page in the browser, then waits until access is allowed there. */
    fun signIn() {
        if (!isConfigured) { status = "This build has no Last.fm key."; return }
        if (busy) return
        busy = true
        status = "Allow access in your browser…"
        appScope.launch {
            try {
                val token = get("auth.getToken", emptyMap()).str("token").ifBlank { throw ServerError("Last.fm didn't answer.") }
                runCatching { Desktop.getDesktop().browse(URI("https://www.last.fm/api/auth/?api_key=$key&token=$token")) }
                repeat(90) {
                    delay(2000)
                    val s = runCatching { post("auth.getSession", mapOf("token" to token), withSession = false)["session"].obj() }.getOrNull()
                    if (s != null && s.str("key").isNotBlank()) { finish(s.str("key"), s.str("name")); return@launch }
                }
                status = "Sign-in timed out. Try again."
            } catch (e: Exception) {
                status = e.message
            } finally {
                busy = false
            }
        }
    }

    private fun finish(sk: String, name: String) {
        session = sk; user = name
        Prefs.set("lastfmSession", sk); Prefs.set("lastfmUser", name)
        status = "Signed in as $name."
        appScope.launch { flush() }
    }

    fun signOut() {
        session = null; user = null
        Prefs.remove("lastfmSession"); Prefs.remove("lastfmUser")
    }

    // ---------------- Scrobbling ----------------

    fun nowPlaying(s: Song) {
        if (!signedIn || s.artist == "Unknown artist") return
        appScope.launch { runCatching { post("track.updateNowPlaying", mapOf("artist" to s.artist, "track" to s.title, "album" to s.album, "duration" to "${s.duration.toInt()}")) } }
    }

    fun scrobble(s: Song, startedAt: Long, length: Double) {
        if (!signedIn || s.artist == "Unknown artist") return
        queue = queue + Pending(s.artist, s.title, s.album, length.toLong(), startedAt)
        pendingCount = queue.size
        Files.save(queue, ListSerializer(Pending.serializer()), "scrobble_queue.json")
        appScope.launch { flush() }
    }

    /** Sends waiting scrobbles, 50 at a time; when offline, they wait. */
    suspend fun flush() {
        if (!signedIn) return
        while (queue.isNotEmpty()) {
            val batch = queue.take(50)
            val p = HashMap<String, String>()
            batch.forEachIndexed { i, s ->
                p["artist[$i]"] = s.artist; p["track[$i]"] = s.track; p["timestamp[$i]"] = "${s.timestamp}"
                if (s.album.isNotBlank()) p["album[$i]"] = s.album
                if (s.duration > 0) p["duration[$i]"] = "${s.duration}"
            }
            try { post("track.scrobble", p) } catch (e: Exception) { DebugLog.info("lastfm", "Scrobbles wait: ${e.message}"); return }
            DebugLog.info("lastfm", "Sent scrobbles")
            queue = queue.drop(batch.size)
            pendingCount = queue.size
            Files.save(queue, ListSerializer(Pending.serializer()), "scrobble_queue.json")
        }
    }

    fun loveIfWanted(s: Song, loved: Boolean) {
        if (!signedIn || !loveFavorites) return
        appScope.launch { runCatching { post(if (loved) "track.love" else "track.unlove", mapOf("artist" to s.artist, "track" to s.title)) } }
    }

    // ---------------- The listening history (for Stats) ----------------

    fun readHistory(): List<Scrobble> = Files.load(ListSerializer(Scrobble.serializer()), "lastfm_history.json") ?: emptyList()

    private suspend fun historyPage(params: Map<String, String>, page: Int): Pair<Int, List<Scrobble>> {
        var last: Exception = ServerError("Last.fm didn't answer.")
        repeat(3) { attempt ->
            try {
                val recent = get("user.getrecenttracks", params + ("page" to "$page"))["recenttracks"].obj() ?: return 0 to emptyList()
                val pages = recent["@attr"].obj().str("totalPages").toIntOrNull() ?: 1
                val items = recent["track"].arr().mapNotNull { t ->
                    val o = t.obj()
                    val uts = o?.get("date").obj().str("uts").toLongOrNull() ?: return@mapNotNull null
                    val artist = o?.get("artist").obj().let { it.str("#text").ifBlank { it.str("name") } }
                    Scrobble(uts, artist, o.str("name"), o?.get("album").obj().str("#text"))
                }
                return pages to items
            } catch (e: Exception) {
                last = e
                delay(1500L * (attempt + 1))
            }
        }
        throw last
    }

    /** The daily check: once imported, newer scrobbles come in by themselves once the last update is a day old. */
    fun refreshIfDue() {
        if (!signedIn || historyCount == 0) return
        if (System.currentTimeMillis() - historyUpdated < 24 * 60 * 60_000L) return
        updateHistory()
    }

    /** Brings in scrobbles newer than the last import (all of them the first time): 4 pages at a time. */
    fun updateHistory() {
        val u = user ?: return
        if (!signedIn || historyBusy) return
        historyBusy = true
        historyStatus = "Starting…"
        appScope.launch {
            try {
                flush()
                if (Prefs.string("lastfmHistoryUser") != u) { Files.file("lastfm_history.json").delete(); Prefs.set("lastfmHistoryUser", u); Prefs.remove("lastfmShared") }
                var all = withContext(Dispatchers.IO) { readHistory() }
                val c = App.server
                if (all.isEmpty() && c != null) {
                    historyStatus = "Getting your history from your server…"
                    all = fetchShared(c, u)
                }
                val newest = all.lastOrNull()?.time ?: 0L
                val params = buildMap {
                    put("user", u); put("limit", "200"); put("to", "${System.currentTimeMillis() / 1000}")
                    if (newest > 0) put("from", "${newest + 1}")
                }
                val first = historyPage(params, 1)
                val pages = maxOf(1, first.first)
                val byPage = HashMap<Int, List<Scrobble>>().apply { put(1, first.second) }
                var done = 1
                for (chunk in (2..pages).chunked(4)) {
                    coroutineScope { chunk.map { n -> async { n to historyPage(params, n).second } }.awaitAll() }.forEach { (n, items) -> byPage[n] = items }
                    done += chunk.size
                    historyStatus = "Importing… ${done * 100 / pages}%"
                }
                val fresh = (1..pages).flatMap { byPage[it] ?: emptyList() }
                val existing = all
                all = withContext(Dispatchers.IO) {
                    val seen = existing.map { it.time }.toHashSet()
                    val merged = existing + fresh.filter { it.time > newest && seen.add(it.time) }.sortedBy { it.time }
                    Files.save(merged, ListSerializer(Scrobble.serializer()), "lastfm_history.json")
                    merged
                }
                historyCount = all.size; historyUpdated = System.currentTimeMillis()
                Prefs.set("lastfmHistoryCount", historyCount.toLong()); Prefs.set("lastfmHistoryUpdated", historyUpdated)
                historyVersion++
                if (c != null) { historyStatus = "Saving it on your server for your other devices…"; share(c, u, all) }
                historyStatus = null
            } catch (e: Exception) {
                DebugLog.warn("lastfm", "History import failed", e)
                historyStatus = "Couldn't reach Last.fm. Check your connection."
            } finally {
                historyBusy = false
            }
        }
    }

    private const val PACK = "IPH1:"
    private val sharedSerializer = MapSerializer(String.serializer(), Int.serializer())

    /** Takes the history parts from the server (same Last.fm account) and saves them here. */
    private suspend fun fetchShared(c: ServerConfig, u: String): List<Scrobble> {
        val named = runCatching { Subsonic.playlistsNamed(c, HistoryShare.PREFIX) }.getOrNull() ?: return emptyList()
        val parts = named.mapNotNull { (name, id) -> HistoryShare.partOf(name)?.let { it to id } }.sortedBy { it.first }
        if (parts.isEmpty()) return emptyList()
        val texts = parts.mapIndexedNotNull { i, (_, id) ->
            historyStatus = "Getting your history from your server… ${i * 100 / parts.size}%"
            runCatching { Subsonic.playlistComment(c, id) }.getOrNull()
        }
        val all = withContext(Dispatchers.Default) {
            val byTime = HashMap<Long, Scrobble>()
            for (t in texts) {
                val json = Sync.unpack(PACK, t) ?: continue
                val part = runCatching { HistoryShare.decode(json) }.getOrNull() ?: continue
                if (!part.user.equals(u, ignoreCase = true)) continue
                for (item in part.items) byTime[item.time] = Scrobble(item.time, item.artist, item.title, item.album)
            }
            byTime.values.sortedBy { it.time }
        }
        if (all.isNotEmpty()) {
            withContext(Dispatchers.IO) { Files.save(all, ListSerializer(Scrobble.serializer()), "lastfm_history.json") }
            Files.save(all.chunked(HistoryShare.PART_SIZE).mapIndexed { i, p -> "${i + 1}" to p.size }.toMap(), sharedSerializer, "lastfm_shared.json")
        }
        return all
    }

    /** Puts the parts this PC has more of than it last put there (normally just the newest) on the server. */
    private suspend fun share(c: ServerConfig, u: String, all: List<Scrobble>) {
        val shared = (Files.load(sharedSerializer, "lastfm_shared.json") ?: emptyMap()).toMutableMap()
        val size = HistoryShare.PART_SIZE
        val changed = all.indices.step(size).map { it / size + 1 }.filter { part -> (shared["$part"] ?: 0) < minOf(size, all.size - (part - 1) * size) }
        if (changed.isEmpty()) return
        val existing = runCatching { Subsonic.playlistsNamed(c, HistoryShare.PREFIX) }.getOrNull() ?: return
        for (part in changed) {
            val slice = all.subList((part - 1) * size, minOf(all.size, part * size))
            val text = withContext(Dispatchers.Default) {
                Sync.pack(PACK, HistoryShare.encode(HistoryPart(u, part, slice.map { HistoryItem(it.time, it.artist, it.title, it.album) })))
            }
            val name = HistoryShare.nameFor(part)
            if (runCatching { Subsonic.writePlaylistComment(c, existing[name], name, text) }.isFailure) return
            shared["$part"] = slice.size
            Files.save(shared, sharedSerializer, "lastfm_shared.json")
        }
    }
}
