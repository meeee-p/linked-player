package com.linkedplayer.app.wear

import android.app.Application
import com.linkedplayer.shared.DebugLog

/** Starts the debug log before anything else runs (the screens, the player, the sync). */
class WatchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
    }
}
