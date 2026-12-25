package com.linkedplayer.app.state

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.LibraryData
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.ServerSync
import com.linkedplayer.app.server.SyncIds
import com.linkedplayer.app.stats.PlayHistory
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.shared.DebugLog

/** After a change: a little later, so several quick edits go in one sync. */
private const val CHANGE_DELAY_MS = 30_000L
/** Plays and History alone wait longer: a sync after every song used the connection the music needs. */
private const val PLAYS_DELAY_MS = 15 * 60_000L

/** When the library syncs with the server (what a sync does is in [ServerSync]). Part of [AppViewModel], as `vm.sync`. Main thread. */
class SyncState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val main = Handler(Looper.getMainLooper())
    private val due = Runnable { start() }
    /** When a planned sync starts, or 0. */
    private var dueAt = 0L

    var on by Saved(ServerSync.enabled(app)) {
        ServerSync.setEnabled(app, it)
        if (it) start()
    }

    private val possible: Boolean get() = on && vm.songsLoaded && RemoteLibrary.server(app) != null

    init {
        ServerSync.load(app)
        LibraryData.onChanged = { main.post { startIn(CHANGE_DELAY_MS) } }
        PlayStats.onPlayRecorded = { main.post { startIn(PLAYS_DELAY_MS) } }
        PlayHistory.onCleared = { startIn(CHANGE_DELAY_MS) }
    }

    /** A sync already due sooner is kept (so a play doesn't push back a library change). */
    private fun startIn(delayMs: Long) {
        val at = System.currentTimeMillis() + delayMs
        if (dueAt in 1..at) return
        main.removeCallbacks(due)
        if (!possible) return
        dueAt = at
        main.postDelayed(due, delayMs)
    }

    /** When the app comes back: only if the last sync was a while ago. */
    fun startIfStale() { if (System.currentTimeMillis() - ServerSync.lastSynced > 60_000) start() }

    /** Syncs favorites, playlists, links, plays and History with the server, now (or right after the sync that's running). */
    fun start() {
        main.removeCallbacks(due)
        dueAt = 0L
        if (!possible) return
        if (ServerSync.syncing) { main.postDelayed(due, 5_000); return }
        PlayHistory.load(app)
        val local = ServerSync.Local(SyncIds(app, vm.songs, vm.albums), PlayHistory.entries, PlayHistory.clearedAt)
        ServerSync.sync(app, local) { applied ->
            DebugLog.info("sync", "From other devices: " + listOfNotNull(
                "library changes".takeIf { applied.libraryChanged },
                "${applied.newPlays} plays".takeIf { applied.newPlays > 0 },
                "History".takeIf { applied.history != null },
            ).ifEmpty { listOf("nothing new") }.joinToString(", "))
            if (applied.libraryChanged) { vm.lists.reload(); vm.groupArt.refresh() }
            applied.history?.let { synced ->
                // Songs played while the sync was running aren't in its result yet.
                val since = PlayHistory.entries.filter { it !in local.history }
                PlayHistory.replaceFromSync(app, (synced + since).filter { it.at > PlayHistory.clearedAt }, applied.historyClearedAt)
            }
        }
    }

    fun close() {
        PlayStats.onPlayRecorded = null
        LibraryData.onChanged = null
        PlayHistory.onCleared = null
        main.removeCallbacks(due)
    }
}
