package com.linkedplayer.app.wear

import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Messages from the phone app:
 * - `/linked-watch/sync` (message): sync now (Settings → Watch → Sync now, or a changed choice)
 * - `/linked-watch/state` (request): what the watch is playing, as JSON (see [PhoneReport])
 * - `/linked-watch/control` (request, an action): control the watch player, answered with the new state
 */
class WatchListener : WearableListenerService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            com.linkedplayer.shared.WearPaths.WATCH_SYNC_NOW -> SyncService.start(applicationContext)
            // Settings → Watch → Clear the stream cache, on the phone.
            com.linkedplayer.shared.WearPaths.WATCH_CLEAR_CACHE -> Thread { WatchCache.clear(applicationContext) }.start()
        }
    }

    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray> {
        val result = TaskCompletionSource<ByteArray>()
        // The phone's Copy debug log asks for the watch's log too (messages are ~100 KB at most).
        if (path == com.linkedplayer.shared.WearPaths.WATCH_GET_LOG) {
            Thread {
                result.trySetResult(com.linkedplayer.shared.DebugLog.tail(applicationContext, "Watch", 90_000).toByteArray())
            }.start()
            return result.task
        }
        // The player lives on the main thread.
        main.post {
            try {
                val player = WatchPlayerService.player
                if (path == com.linkedplayer.shared.WearPaths.WATCH_CONTROL) PhoneReport.control(applicationContext, player, String(request))
                // Let the player settle (e.g. the next song start) before answering.
                main.postDelayed({
                    result.trySetResult(PhoneReport.state(applicationContext, WatchPlayerService.player).toString().toByteArray())
                }, if (path == com.linkedplayer.shared.WearPaths.WATCH_CONTROL) 300L else 0L)
            } catch (e: Exception) {
                result.trySetException(e)
            }
        }
        return result.task
    }
}
