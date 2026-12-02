package com.linkedplayer.app.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** How syncing is going, for the screens. Main thread. */
object SyncState {
    var running by mutableStateOf(false)
        internal set
    var done by mutableIntStateOf(0)
        internal set
    var total by mutableIntStateOf(0)
        internal set
    /** The last problem, or null. */
    var message by mutableStateOf<String?>(null)
        internal set
    var lastSync by mutableLongStateOf(0L)
        internal set

    fun load(context: Context) {
        lastSync = prefs(context).getLong("lastSync", 0L)
    }

    internal fun prefs(context: Context) = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
}

/**
 * Copies music from the phone (see WatchSync in the phone app): asks for the list of songs, removes
 * songs that are no longer wanted, then copies each missing song file and its album cover.
 * Runs in the foreground with a progress notification, so it keeps going after the app closes.
 */
class SyncService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var working = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground("Getting ready…", 0, 0)
        if (!working) {
            working = true
            main.post { SyncState.running = true; SyncState.message = null; SyncState.done = 0; SyncState.total = 0 }
            thread(name = "watch-sync") {
                com.linkedplayer.shared.DebugLog.info("sync", "Sync started")
                val problem = runCatching { WatchSyncer(this, ::updateNotification).run() }.exceptionOrNull()
                if (problem != null) com.linkedplayer.shared.DebugLog.warn("sync", "Sync stopped: ${problem.message}", problem) else com.linkedplayer.shared.DebugLog.info("sync", "Sync finished")
                working = false
                main.post {
                    SyncState.running = false
                    if (problem != null) SyncState.message = problem.message ?: "Sync stopped. Try again."
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    // ---- Notification ----

    private fun notification(text: String, done: Int, total: Int): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Syncing music", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WearActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (total > 0) "Copying music · ${done + 1} of $total" else "Syncing music")
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun startInForeground(text: String, done: Int, total: Int) {
        val n = notification(text, done, total)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIFICATION_ID, n)
    }

    private fun updateNotification(text: String, done: Int, total: Int) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text, done, total)) }
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIFICATION_ID = 7

        /** Starts a sync; false if Android didn't allow it right now (the app syncs when opened). */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, SyncService::class.java))
            true
        } catch (e: Exception) {
            SyncState.prefs(context).edit().putBoolean("pending", true).apply()
            false
        }
    }
}
