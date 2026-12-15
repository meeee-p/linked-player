package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * The Last.fm account (Last.fm tab): sign-in, scrobbles waiting to be sent, loved tracks and imported play counts.
 * Part of [AppViewModel] (as `vm.lastFm`), split out to keep that file manageable.
 */
class LastFmState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val main = Handler(Looper.getMainLooper())
    /** The Last.fm web service client (scrobbling itself happens in the player). */
    val client = LastFm(app)
    private val settings = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)

    var user by mutableStateOf(client.username)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var pendingScrobbles by mutableIntStateOf(0)
        private set

    var loveOnLastFm by mutableStateOf(settings.getBoolean("loveOnLastFm", true))
        private set

    // When a song is scrobbled (Settings → Last.fm); the player reads the same prefs (ScrobbleTiming).
    var scrobblePercent by mutableIntStateOf(ScrobbleTiming.percent(app))
        private set
    var scrobbleMinutes by mutableIntStateOf(ScrobbleTiming.minutes(app))
        private set
    var scrobbleShortest by mutableIntStateOf(ScrobbleTiming.shortest(app))
        private set

    fun changeScrobbleTiming(percent: Int = scrobblePercent, minutes: Int = scrobbleMinutes, shortest: Int = scrobbleShortest) {
        scrobblePercent = percent
        scrobbleMinutes = minutes
        scrobbleShortest = shortest
        ScrobbleTiming.save(app, percent, minutes, shortest)
    }

    // ---- Last.fm listening history, for combined Listening Stats (see ScrobbleHistory) ----

    var historyBusy by mutableStateOf(false)
        private set
    /** "Page 3 of 120" while importing, or the last problem. */
    var historyStatus by mutableStateOf<String?>(null)
        private set
    var historyCount by mutableIntStateOf(ScrobbleHistory.count(app))
        private set
    var historyUpdated by mutableStateOf(ScrobbleHistory.lastImport(app))
        private set
    /** Goes up each time new scrobbles arrive, so Listening Stats reloads. */
    var historyVersion by mutableIntStateOf(0)
        private set

    /**
     * The daily check: once the history has been imported, new scrobbles (from anywhere) are
     * fetched by themselves when the app opens and the last check is a day old.
     */
    fun refreshIfDue() {
        if (!client.isLoggedIn || historyCount == 0) return
        if (System.currentTimeMillis() - historyUpdated < 24 * 60 * 60_000L) return
        updateHistory()
    }

    private var autoImportTried = false

    /** Stats opened while signed in with no history here: import it once per run. */
    fun importIfMissing() {
        if (autoImportTried || !client.isLoggedIn || historyCount > 0 || historyBusy) return
        autoImportTried = true
        com.linkedplayer.shared.DebugLog.info("lastfm", "No Last.fm history on this phone yet: bringing it in for Stats")
        updateHistory()
    }

    /** Fetches scrobbles newer than the last import (all of them the first time). */
    fun updateHistory() {
        if (historyBusy || !client.isLoggedIn) return
        historyBusy = true
        historyStatus = "Starting…"
        thread {
            val error = try {
                client.flush() // waiting scrobbles first, so they're in the history
                // Another device already imported it? Take it from the server instead of Last.fm.
                val user = client.username
                if (user != null && ScrobbleHistory.count(app) == 0) {
                    runCatching {
                        ScrobbleHistory.fetchFromServer(app, user) { part, parts ->
                            main.post { historyStatus = "Getting your history from your server… ${part * 100 / parts.coerceAtLeast(1)}%" }
                        }
                    }
                }
                var shown = -1
                ScrobbleHistory.update(app, client) { done, pages ->
                    // Only when the percentage changes, so a long import doesn't flood the screen.
                    val percent = if (pages > 1) done * 100 / pages else -1
                    if (percent != shown) {
                        shown = percent
                        main.post { historyStatus = if (percent >= 0) "Importing… $percent%" else "Importing…" }
                    }
                }
                // Then put it on the server, so the other devices don't have to import it.
                if (user != null) {
                    main.post { historyStatus = "Saving it on your server for your other devices…" }
                    runCatching { ScrobbleHistory.shareToServer(app, user) }
                }
                null
            } catch (e: LastFmException) {
                com.linkedplayer.shared.DebugLog.warn("lastfm", "History import failed", e)
                e.message ?: "Last.fm error"
            } catch (e: Exception) {
                com.linkedplayer.shared.DebugLog.warn("lastfm", "History import failed", e)
                "Couldn't reach Last.fm. Check your connection."
            }
            main.post {
                historyBusy = false
                historyStatus = error
                historyCount = ScrobbleHistory.count(app)
                historyUpdated = ScrobbleHistory.lastImport(app)
                historyVersion++
            }
        }
    }

    fun changeLoveOnLastFm(enabled: Boolean) {
        loveOnLastFm = enabled
        settings.edit().putBoolean("loveOnLastFm", enabled).apply()
    }

    /**
     * Imports play counts and last-played times from Last.fm. Each song's Last.fm count replaces
     * the counts this app made before (those plays were scrobbled, so Last.fm already has them).
     */
    fun importPlayCounts() {
        if (busy || !client.isLoggedIn) return
        busy = true
        status = "Importing play counts…"
        val library = vm.songs
        val ctx = app
        thread {
            val message = try {
                client.flush() // send waiting scrobbles first, so they're included
                val top = client.topTracks()
                val recent = client.recentTracks()
                val match = LovedMatcher(library)
                val counts = HashMap<Long, Int>()
                for (t in top) {
                    val song = match.find(t.artist, t.title) ?: continue
                    counts[song.id] = (counts[song.id] ?: 0) + t.plays
                }
                val lastPlayed = HashMap<Long, Long>()
                for (r in recent) {
                    val song = match.find(r.artist, r.title) ?: continue
                    if (r.time > (lastPlayed[song.id] ?: 0L)) lastPlayed[song.id] = r.time
                }
                val stats = PlayStats.load(ctx).toMutableMap()
                for (id in counts.keys + lastPlayed.keys) {
                    val old = stats[id] ?: PlayStat()
                    val imported = counts[id]
                    stats[id] = PlayStat(
                        lastFm = imported ?: old.lastFm,
                        local = if (imported != null) 0 else old.local,
                        lastPlayed = maxOf(old.lastPlayed, lastPlayed[id] ?: 0L),
                    )
                }
                PlayStats.save(ctx, stats)
                "Imported play counts for ${songCount(counts.size)}."
            } catch (e: LastFmException) {
                e.message ?: "Last.fm error"
            } catch (e: Exception) {
                "Couldn't reach Last.fm. Check your connection."
            }
            main.post {
                busy = false
                status = message
            }
        }
    }

    fun refresh() {
        user = client.username
        thread {
            val count = client.pendingCount()
            main.post { pendingScrobbles = count }
        }
    }

    /**
     * Two-way sync between Last.fm loved tracks and Favorite Songs. Never removes anything:
     * loved tracks found on this phone become vm.favorites, and vm.favorites get loved on Last.fm.
     */
    fun syncLovedTracks() {
        if (busy || !client.isLoggedIn) return
        busy = true
        status = null
        val library = vm.songs
        val currentFavorites = vm.favorites
        thread {
            val message = try {
                val loved = client.lovedTracks()
                val match = LovedMatcher(library)
                val favoriteSetBefore = currentFavorites.toSet()
                val matchedIds = LinkedHashSet<Long>()
                var notOnPhone = 0
                for ((artist, title) in loved) {
                    val song = match.find(artist, title)
                    if (song != null) matchedIds.add(song.id) else notOnPhone++
                }
                val newFavorites = matchedIds.filterNot { it in favoriteSetBefore }
                val lovedKeys = loved.map { LovedMatcher.key(it.first, it.second) }.toHashSet()
                val favoriteSet = currentFavorites.toSet()
                val toLove = library.filter { it.id in favoriteSet && it.artist != UNKNOWN_ARTIST }
                    .filter { LovedMatcher.key(it.artist, it.title) !in lovedKeys }
                for (song in toLove) client.love(song.artist, song.title, true)
                main.post { vm.replaceFavorites(vm.favorites + newFavorites.filterNot { it in vm.favoriteIds }) }
                buildString {
                    append("Synced. ")
                    append("${newFavorites.size} added to Favorite Songs, ${toLove.size} loved on Last.fm.")
                    if (notOnPhone > 0) append(" $notOnPhone loved tracks aren't on this phone.")
                }
            } catch (e: LastFmException) {
                e.message ?: "Last.fm error"
            } catch (e: Exception) {
                "Couldn't reach Last.fm. Check your connection."
            }
            main.post {
                busy = false
                status = message
            }
        }
    }

    fun login(user: String, password: String) {
        if (busy) return
        busy = true
        status = null
        thread {
            val msg = try {
                val name = client.login(user.trim(), password)
                client.flush()
                "Logged in as $name"
            } catch (e: LastFmException) {
                if (e.code == 4) "Wrong username or password." else (e.message ?: "Last.fm error")
            } catch (e: Exception) {
                "Couldn't reach Last.fm. Check your connection."
            }
            main.post {
                busy = false
                status = msg
                refresh()
            }
        }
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
        thread {
            val result = runCatching { client.requestToken() }
            main.post {
                busy = false
                result.onSuccess { token ->
                    pendingToken = token
                    val url = client.authUrl(token)
                    signInUrl = url
                    open(url)
                    pollSignIn(token, System.currentTimeMillis())
                }.onFailure {
                    status = "Couldn't reach Last.fm. Check your connection."
                }
            }
        }
    }

    /** Checks every 2 seconds (for up to 15 minutes) whether access was allowed. */
    private fun pollSignIn(token: String, started: Long) {
        if (pendingToken != token) return
        if (System.currentTimeMillis() - started > 15 * 60_000L) {
            cancelSignIn()
            status = "Sign-in timed out. Try again."
            return
        }
        thread {
            val name = runCatching { client.finishSignIn(token) }
            main.post {
                if (pendingToken != token) return@post
                val n = name.getOrNull()
                when {
                    n != null -> {
                        pendingToken = null
                        signInUrl = null
                        status = "Logged in as $n"
                        refresh()
                        thread { client.flush() }
                        // Come back from the browser by ourselves.
                        val app = app
                        app.startActivity(
                            android.content.Intent(app, MainActivity::class.java).addFlags(
                                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        )
                    }
                    name.exceptionOrNull() is LastFmException -> {
                        cancelSignIn()
                        status = name.exceptionOrNull()?.message ?: "Last.fm error"
                    }
                    else -> main.postDelayed({ pollSignIn(token, started) }, 2000)
                }
            }
        }
    }

    fun cancelSignIn() {
        pendingToken = null
        signInUrl = null
    }

    fun logout() {
        client.logout()
        status = null
        refresh()
    }

    fun sendPendingScrobbles() {
        if (busy) return
        busy = true
        thread {
            val error = client.flush()
            main.post {
                busy = false
                status = error ?: "All scrobbles sent"
                refresh()
            }
        }
    }
}
