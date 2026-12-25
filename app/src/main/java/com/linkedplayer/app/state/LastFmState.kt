package com.linkedplayer.app.state

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.MainActivity
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.app.stats.LastFmException
import com.linkedplayer.app.stats.LovedMatcher
import com.linkedplayer.app.stats.PlayStat
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.app.stats.ScrobbleHistory
import com.linkedplayer.app.stats.ScrobbleTiming
import com.linkedplayer.shared.DebugLog
import com.linkedplayer.shared.songCount

/**
 * The Last.fm account (Settings → Last.fm): sign-in, scrobbles waiting to be sent, loved tracks and
 * imported play counts. Scrobbling itself happens in the player. Part of [AppViewModel], as `vm.lastFm`.
 */
class LastFmState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    val client = LastFm(app)

    var user by mutableStateOf(client.username)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var pendingScrobbles by mutableIntStateOf(0)
        private set

    fun refresh() {
        user = client.username
        vm.background(client::pendingCount) { pendingScrobbles = it.getOrDefault(0) }
    }

    private fun problem(e: Throwable): String {
        DebugLog.warn("lastfm", "Last.fm didn't work", e)
        return when {
            e !is LastFmException -> "Couldn't reach Last.fm. Check your connection."
            e.code == 4 -> "Wrong username or password."
            else -> e.message ?: "Last.fm error"
        }
    }

    /** Does [work] with Last.fm, one thing at a time. [status] then shows its answer, or what went wrong. */
    private fun ask(starting: String? = null, work: () -> String) {
        if (busy) return
        busy = true
        status = starting
        vm.background(work) { answer ->
            busy = false
            status = answer.getOrElse(::problem)
            refresh()
        }
    }

    // ---- When a song is scrobbled, and what's loved (the player reads the same prefs) ----

    var loveOnLastFm by Saved(LastFm.lovesFavorites(app)) { LastFm.setLovesFavorites(app, it) }
    var scrobblePercent by Saved(ScrobbleTiming.percent(app)) { saveTiming() }
    var scrobbleMinutes by Saved(ScrobbleTiming.minutes(app)) { saveTiming() }
    var scrobbleShortest by Saved(ScrobbleTiming.shortest(app)) { saveTiming() }

    private fun saveTiming(): Unit = ScrobbleTiming.save(app, scrobblePercent, scrobbleMinutes, scrobbleShortest)

    // ---- Listening history, for combined Listening Stats (see ScrobbleHistory) ----

    var historyBusy by mutableStateOf(false)
        private set
    /** "Importing… 12%", or the last problem. */
    var historyStatus by mutableStateOf<String?>(null)
        private set
    var historyCount by mutableIntStateOf(ScrobbleHistory.count(app))
        private set
    var historyUpdated by mutableLongStateOf(ScrobbleHistory.lastImport(app))
        private set
    /** Goes up each time new scrobbles arrive, so Listening Stats reloads. */
    var historyVersion by mutableIntStateOf(0)
        private set
    private var importTried = false

    /**
     * The daily check: once the history has been imported, new scrobbles (from anywhere) are
     * fetched by themselves when the app opens and the last check is a day old.
     */
    fun refreshIfDue() {
        if (historyCount > 0 && System.currentTimeMillis() - historyUpdated >= 24 * 60 * 60_000L) updateHistory()
    }

    /** Stats opened while signed in with no history here: import it once per run. */
    fun importIfMissing() {
        if (importTried || !client.isLoggedIn || historyCount > 0 || historyBusy) return
        importTried = true
        DebugLog.info("lastfm", "No Last.fm history on this phone yet: bringing it in for Stats")
        updateHistory()
    }

    /** Fetches scrobbles newer than the last import (all of them the first time). */
    fun updateHistory() {
        if (historyBusy || !client.isLoggedIn) return
        historyBusy = true
        historyStatus = "Starting…"
        fun say(what: String) = vm.onMain { historyStatus = what }
        vm.background({
            client.flush() // waiting scrobbles first, so they're in the history
            val user = client.username
            // Another device already imported it? Take it from the server instead of Last.fm.
            if (user != null && ScrobbleHistory.count(app) == 0) runCatching {
                ScrobbleHistory.fetchFromServer(app, user) { part, parts -> say("Getting your history from your server… ${part * 100 / parts.coerceAtLeast(1)}%") }
            }
            var shown = -1
            ScrobbleHistory.update(app, client) { done, pages ->
                // Only when the percentage changes, so a long import doesn't flood the screen.
                val percent = if (pages > 1) done * 100 / pages else -1
                if (percent != shown) {
                    shown = percent
                    say(if (percent >= 0) "Importing… $percent%" else "Importing…")
                }
            }
            // Then put it on the server, so the other devices don't have to import it.
            if (user != null) {
                say("Saving it on your server for your other devices…")
                runCatching { ScrobbleHistory.shareToServer(app, user) }
            }
        }) { result ->
            historyBusy = false
            historyStatus = result.exceptionOrNull()?.let(::problem)
            historyCount = ScrobbleHistory.count(app)
            historyUpdated = ScrobbleHistory.lastImport(app)
            historyVersion++
        }
    }

    // ---- Play counts and loved tracks ----

    /**
     * Imports play counts and last-played times from Last.fm. Each song's Last.fm count replaces
     * the counts this app made before (those plays were scrobbled, so Last.fm already has them).
     */
    fun importPlayCounts() {
        if (!client.isLoggedIn) return
        val library = vm.songs
        ask("Importing play counts…") {
            client.flush() // send waiting scrobbles first, so they're included
            val match = LovedMatcher(library)
            val counts = HashMap<Long, Int>()
            for (t in client.topTracks()) match.find(t.artist, t.title)?.let { counts.merge(it.id, t.plays, Int::plus) }
            val lastPlayed = HashMap<Long, Long>()
            for (r in client.recentTracks()) match.find(r.artist, r.title)?.let { lastPlayed.merge(it.id, r.time, ::maxOf) }
            PlayStats.update(app) { stats ->
                for (id in counts.keys + lastPlayed.keys) {
                    val old = stats[id] ?: PlayStat()
                    val imported = counts[id]
                    stats[id] = PlayStat(
                        lastFm = imported ?: old.lastFm,
                        local = if (imported != null) 0 else old.local,
                        lastPlayed = maxOf(old.lastPlayed, lastPlayed[id] ?: 0L),
                    )
                }
            }
            "Imported play counts for ${songCount(counts.size)}."
        }
    }

    /**
     * Two-way sync between Last.fm loved tracks and Favorite Songs. Never removes anything:
     * loved tracks found on this phone become favorites, and favorites get loved on Last.fm.
     */
    fun syncLovedTracks() {
        if (!client.isLoggedIn) return
        val library = vm.songs
        val favorites = vm.lists.favoriteIds
        ask {
            val loved = client.lovedTracks()
            val match = LovedMatcher(library)
            val found = loved.map { (artist, title) -> match.find(artist, title)?.id }
            val added = found.filterNotNull().distinct().filterNot { it in favorites }
            val known = loved.map { (artist, title) -> LovedMatcher.key(artist, title) }.toSet()
            val toLove = library.filter { it.id in favorites && it.artist != UNKNOWN_ARTIST && LovedMatcher.key(it.artist, it.title) !in known }
            for (song in toLove) client.love(song.artist, song.title, true)
            vm.onMain { vm.lists.saveFavorites((vm.lists.favorites + added).distinct()) }
            val missing = found.count { it == null }
            "Synced. ${added.size} added to Favorite Songs, ${toLove.size} loved on Last.fm." +
                if (missing > 0) " $missing loved tracks aren't on this phone." else ""
        }
    }

    fun sendPendingScrobbles() = ask { client.flush() ?: "All scrobbles sent" }

    // ---- Signing in ----

    fun login(user: String, password: String) = ask {
        val name = client.login(user.trim(), password)
        client.flush()
        "Logged in as $name"
    }

    fun logout() {
        client.logout()
        status = null
        refresh()
    }

    /** Set while waiting for the user to allow access on the Last.fm website. */
    var signInUrl by mutableStateOf<String?>(null)
        private set
    private var pendingToken: String? = null

    /** Opens Last.fm's "allow access" page; the app watches for the answer and comes back by itself. */
    fun startSignIn(open: (String) -> Unit) {
        if (busy) return
        busy = true
        status = null
        vm.background(client::requestToken) { result ->
            busy = false
            result.onSuccess { token ->
                pendingToken = token
                signInUrl = client.authUrl(token).also(open)
                watchSignIn(token, System.currentTimeMillis() + 15 * 60_000L)
            }.onFailure { status = problem(it) }
        }
    }

    /** Checks every 2 seconds, until [until], whether access was allowed. */
    private fun watchSignIn(token: String, until: Long) {
        if (pendingToken != token) return
        if (System.currentTimeMillis() > until) {
            cancelSignIn()
            status = "Sign-in timed out. Try again."
            return
        }
        vm.background({ client.finishSignIn(token) }) { result ->
            if (pendingToken != token) return@background
            val name = result.getOrNull()
            val error = result.exceptionOrNull()
            when {
                name != null -> {
                    cancelSignIn()
                    status = "Logged in as $name"
                    refresh()
                    vm.background(client::flush)
                    // Come back from the browser by ourselves.
                    app.startActivity(Intent(app, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    ))
                }
                error is LastFmException -> {
                    cancelSignIn()
                    status = problem(error)
                }
                else -> vm.onMain(2000) { watchSignIn(token, until) } // not allowed yet, or no connection for a moment
            }
        }
    }

    fun cancelSignIn() {
        pendingToken = null
        signInUrl = null
    }
}
