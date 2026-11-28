package com.linkedplayer.app

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * What the watch copies and streams (Settings → Watch), and asking it to sync or clear its cache.
 * Part of [AppViewModel] (as `vm.watch`), split out to keep that file manageable.
 */
class WatchSettings(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val main = Handler(Looper.getMainLooper())

    var playlistIds by mutableStateOf(WatchSync.playlistIds(app))
        private set
    var favoriteSongs by mutableStateOf(WatchSync.favoriteSongs(app))
        private set
    var favoriteAlbums by mutableStateOf(WatchSync.favoriteAlbums(app))
        private set

    fun setPlaylist(playlist: Playlist, on: Boolean) {
        val ctx = app
        WatchSync.setPlaylist(ctx, playlist.id, on)
        playlistIds = WatchSync.playlistIds(ctx)
        vm.showSnack(if (on) "\"${playlist.name}\" will be copied to your watch" else "\"${playlist.name}\" will be removed from your watch")
        WatchSync.requestSync(ctx)
    }

    fun changeFavoriteSongs(on: Boolean) {
        val ctx = app
        WatchSync.setFavoriteSongs(ctx, on)
        favoriteSongs = on
        WatchSync.requestSync(ctx)
    }

    fun changeFavoriteAlbums(on: Boolean) {
        val ctx = app
        WatchSync.setFavoriteAlbums(ctx, on)
        favoriteAlbums = on
        WatchSync.requestSync(ctx)
    }

    var serverUrl by mutableStateOf(WatchSync.watchServerUrl(app))
        private set

    fun changeServerUrl(url: String) {
        val ctx = app
        WatchSync.setWatchServerUrl(ctx, url)
        serverUrl = WatchSync.watchServerUrl(ctx)
        vm.showSnack(if (serverUrl.isBlank()) "Streaming on the watch is off" else "Saved. The watch picks it up when it next syncs.")
        WatchSync.requestSync(ctx)
    }

    var cacheMb by mutableIntStateOf(WatchSync.watchCacheMb(app))
        private set

    fun changeCacheMb(mb: Int) {
        val ctx = app
        WatchSync.setWatchCacheMb(ctx, mb)
        cacheMb = mb
        WatchSync.requestSync(ctx)
    }

    fun clearCache() {
        WatchSync.clearWatchCache(app) { ok ->
            main.post { vm.showSnack(if (ok) "Cleared the songs your watch saved while streaming" else "Couldn't reach your watch") }
        }
    }

    /** Bumped to re-read the last watch sync note. */
    var syncTick by mutableIntStateOf(0)
        private set

    fun syncNow() {
        WatchSync.requestSync(app) { ok ->
            main.post {
                syncTick++
                vm.showSnack(if (ok) "Asked your watch to sync. Open Linked Player on it to see progress." else "Couldn't reach your watch. Is it connected?")
            }
        }
    }
}
