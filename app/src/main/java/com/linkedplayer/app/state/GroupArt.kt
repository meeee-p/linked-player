package com.linkedplayer.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.library.ArtColors
import java.util.concurrent.Executors

/** The color each linked group's bar takes from its album art, worked out in the background. Part of [AppViewModel], as `vm.groupArt`. */
class GroupArt(private val vm: AppViewModel) {
    /** Group id -> color. Groups without usable art aren't in here. */
    var colors by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private val known = HashMap<List<Long>, Int?>() // by the group's songs, in order; only touched by the worker

    /** Again for the groups there are now. */
    fun refresh() {
        if (!vm.songsLoaded) return
        val groups = vm.lists.groups + vm.lists.playlists.flatMap { it.groups }
        worker.execute {
            val found = groups.mapNotNull { g ->
                if (g.songIds !in known) known[g.songIds] = ArtColors.colorFor(vm.getApplication(), g.songIds)
                known[g.songIds]?.let { g.id to it }
            }.toMap()
            vm.onMain { colors = found }
        }
    }

    /** The songs' covers may have changed. */
    fun forget() = worker.execute { known.clear() }

    fun close() { worker.shutdownNow() }
}
