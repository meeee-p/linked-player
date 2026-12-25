package com.linkedplayer.app.state

import android.app.Application
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.app.player.LoudnessScanner
import com.linkedplayer.app.player.LoudnessStore
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.shared.songCount
import kotlin.concurrent.thread

/**
 * Measuring the loudness of songs without ReplayGain (Settings → Sound), so volume leveling works
 * for them too. Part of [AppViewModel], as `vm.loudness`.
 */
class LoudnessScan(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()

    var running by mutableStateOf(false)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var measured by mutableIntStateOf(LoudnessStore.all(app).size)
        private set
    @Volatile
    private var stopped = false

    /** Measures every song not measured yet. Saves as it goes, so it can be stopped and resumed. */
    fun start() {
        if (running || !vm.songsLoaded) return
        val albums = vm.albums
        val entries = HashMap(LoudnessStore.all(app))
        val todo = vm.songs.filter { it.id !in entries && !RemoteLibrary.isRemote(it.id) }
        if (todo.isEmpty()) return vm.showSnack("Every song has been measured")
        stopped = false
        running = true
        done = 0
        total = todo.size
        thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            fun save() = LoudnessStore.withAlbumLoudness(entries, albums).also { LoudnessStore.save(app, it) }
            var failed = 0
            for ((i, song) in todo.withIndex()) {
                if (stopped) break
                val result = LoudnessScanner.measure(app, song)
                if (result != null) entries[song.id] = LoudnessStore.Entry(result.lufs, result.seconds) else failed++
                if (i % 10 == 9) save()
                vm.onMain { done = i + 1 }
            }
            val all = save()
            vm.onMain {
                val finished = done == total
                running = false
                measured = all.size
                vm.showSnack(
                    when {
                        !finished -> "Scan paused. It picks up where it left off next time."
                        failed > 0 -> "Loudness scan finished. ${songCount(failed)} couldn't be read."
                        else -> "Loudness scan finished"
                    }
                )
            }
        }
    }

    fun stop() { stopped = true }
}
