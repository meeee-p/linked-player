package com.linkedplayer.app

import android.app.Application
import com.linkedplayer.shared.DebugLog

/** Starts the debug log before anything else runs (the activity, the player, the watch bridge). */
class LinkedApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
    }
}
