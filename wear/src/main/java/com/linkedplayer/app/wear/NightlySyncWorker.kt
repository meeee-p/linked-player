package com.linkedplayer.app.wear

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Syncs by itself while the watch is on its charger and on Wi-Fi (usually overnight), so new
 * favorites and playlist changes are there without opening the app. Android gives each run about
 * ten minutes; a big first sync just carries on over the next runs (finished songs are kept).
 */
class NightlySyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (SyncState.running) return Result.success() // Sync now is already at it
        runCatching { WatchSyncer(applicationContext, isStopped = { isStopped }).run() }
        return Result.success()
    }

    companion object {
        private const val NAME = "nightly-sync"

        /** Sets up the repeating sync (safe to call every time the app opens). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<NightlySyncWorker>(4, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresCharging(true)
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
