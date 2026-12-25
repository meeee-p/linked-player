package com.linkedplayer.app.state

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.watch.WatchSync

/** What the watch copies and streams (Settings → Watch), and asking it to sync or clear its cache. Part of [AppViewModel], as `vm.watch`. */
class WatchSettings(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()

    /** A setting the watch is told about right away. */
    private fun <T> told(start: T, save: (T) -> Unit) = Saved(start) { save(it); WatchSync.requestSync(app) }

    var favoriteSongs by told(WatchSync.favoriteSongs(app)) { WatchSync.setFavoriteSongs(app, it) }
    var favoriteAlbums by told(WatchSync.favoriteAlbums(app)) { WatchSync.setFavoriteAlbums(app, it) }
    var cacheMb by told(WatchSync.watchCacheMb(app)) { WatchSync.setWatchCacheMb(app, it) }
    var playlistIds by told(WatchSync.playlistIds(app)) { WatchSync.setPlaylistIds(app, it) }
        private set
    var serverUrl by told(WatchSync.watchServerUrl(app)) { WatchSync.setWatchServerUrl(app, it) }
        private set

    fun setPlaylist(playlist: Playlist, on: Boolean) {
        playlistIds = if (on) playlistIds + playlist.id else playlistIds - playlist.id
        vm.showSnack("\"${playlist.name}\" will be " + if (on) "copied to your watch" else "removed from your watch")
    }

    fun changeServerUrl(url: String) {
        serverUrl = url.trim().trimEnd('/')
        vm.showSnack(if (serverUrl.isBlank()) "Streaming on the watch is off" else "Saved. The watch picks it up when it next syncs.")
    }

    fun clearCache() = WatchSync.clearWatchCache(app) { ok ->
        vm.onMain { vm.showSnack(if (ok) "Cleared the songs your watch saved while streaming" else "Couldn't reach your watch") }
    }

    /** Bumped to re-read the last watch sync note. */
    var syncTick by mutableIntStateOf(0)
        private set

    fun syncNow() = WatchSync.requestSync(app) { ok ->
        vm.onMain {
            syncTick++
            vm.showSnack(if (ok) "Asked your watch to sync. Open Linked Player on it to see progress." else "Couldn't reach your watch. Is it connected?")
        }
    }
}
