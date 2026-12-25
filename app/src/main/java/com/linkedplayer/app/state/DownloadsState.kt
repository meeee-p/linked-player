package com.linkedplayer.app.state

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality
import com.linkedplayer.shared.songCount

/** Server songs downloaded to the phone, and asking for more. Part of [AppViewModel], as `vm.downloads`. */
class DownloadsState(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()

    /** Each song's download, by song id. */
    val states: Map<Long, Downloads.State> get() = Downloads.states
    private var watching = false

    /** Songs waiting for you to pick a download quality; shows the quality dialog. */
    var request by mutableStateOf<List<Song>?>(null)
        private set

    fun isDone(song: Song) = states[song.id] == Downloads.State.Done

    /** Looks how the downloads are doing, and again every 2 s while there are any. */
    fun refresh() {
        Downloads.refresh(app)
        if (Downloads.pendingCount == 0 || watching) return
        watching = true
        vm.onMain(2000) { watching = false; refresh() }
    }

    /** Downloads [songs], asking for the quality first unless one is set. */
    fun ask(songs: List<Song>) {
        val todo = songs.filter { RemoteLibrary.isRemote(it.id) && states[it.id].let { s -> s != Downloads.State.Done && s != Downloads.State.Pending } }
        val quality = vm.settings.downloadQuality
        when {
            todo.isEmpty() -> vm.showSnack("Already downloaded")
            quality == null -> request = todo
            else -> start(todo, quality)
        }
    }

    fun cancelRequest() { request = null }

    fun start(songs: List<Song>, quality: StreamQuality, remember: Boolean = false) {
        request = null
        if (remember) vm.settings.downloadQuality = quality
        val multiDisc = vm.albums.filter { a -> a.songs.distinctBy { it.disc }.size > 1 }.map { it.id }.toSet()
        val n = Downloads.download(app, songs, multiDisc, quality)
        refresh()
        vm.showSnack(if (n == 0) "Already downloaded" else "Downloading ${songCount(n)}")
    }

    fun remove(songs: List<Song>) {
        Downloads.remove(app, songs.map { it.id })
        vm.showSnack(if (songs.size == 1) "Download removed. The song still streams from your server." else "Downloads removed. The songs still stream from your server.")
    }

    fun removeAll() {
        Downloads.removeAll(app)
        vm.showSnack("All downloads removed")
    }
}
