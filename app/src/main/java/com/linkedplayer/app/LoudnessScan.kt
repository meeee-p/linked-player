package com.linkedplayer.app

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * Measuring the loudness of songs without ReplayGain (Settings → Sound), so volume leveling works for them too.
 * Part of [AppViewModel] (as `vm.loudness`), split out to keep that file manageable.
 */
class LoudnessScan(private val vm: AppViewModel) {
    private val app: Application = vm.getApplication()
    private val main = Handler(Looper.getMainLooper())

    var running by mutableStateOf(false)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var measured by mutableIntStateOf(LoudnessStore.all(app).size)
        private set
    @Volatile
    private var stopScan = false

    /** Measures every song not measured yet. Saves as it goes, so it can be stopped and resumed. */
    fun start() {
        if (running || !vm.songsLoaded) return
        val ctx = app
        val library = vm.songs
        val albumList = vm.albums
        val already = LoudnessStore.all(ctx)
        val todo = library.filter { it.id !in already && !RemoteLibrary.isRemote(it.id) }
        if (todo.isEmpty()) {
            vm.showSnack("Every song has been measured")
            return
        }
        stopScan = false
        running = true
        done = 0
        total = todo.size
        thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val entries = HashMap(already)
            var failed = 0
            var stopped = false
            for ((i, song) in todo.withIndex()) {
                if (stopScan) {
                    stopped = true
                    break
                }
                val result = LoudnessScanner.measure(ctx, song)
                if (result != null) entries[song.id] = LoudnessStore.Entry(result.lufs, result.seconds) else failed++
                if (i % 10 == 9) LoudnessStore.save(ctx, LoudnessStore.withAlbumLoudness(entries, albumList))
                main.post { done = i + 1 }
            }
            val final = LoudnessStore.withAlbumLoudness(entries, albumList)
            LoudnessStore.save(ctx, final)
            main.post {
                running = false
                measured = final.size
                vm.showSnack(
                    when {
                        stopped -> "Scan paused. It picks up where it left off next time."
                        failed > 0 -> "Loudness scan finished. $failed vm.songs couldn't be read."
                        else -> "Loudness scan finished"
                    }
                )
            }
        }
    }

    fun stop() {
        stopScan = true
    }
}
