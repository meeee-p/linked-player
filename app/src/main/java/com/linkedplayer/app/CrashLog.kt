package com.linkedplayer.app

import android.content.Context
import com.linkedplayer.shared.DebugText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves the details of a crash so the app can show them on the next launch. */
object CrashLog {
    private fun file(context: Context) = File(context.applicationContext.filesDir, "last_crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                // Written straight away (the app is about to close).
                File(app.filesDir, "debug.log").appendText(
                    DebugText.line(
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()), 'E', "crash",
                        error.stackTraceToString().take(500)
                    ) + "\n"
                )
            }
            runCatching {
                file(app).writeText(
                    "Linked Player ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}\n\n" +
                        error.stackTraceToString().take(8000)
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The last crash report, removing it so it's only shown once. */
    fun take(context: Context): String? {
        val f = file(context)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull().also { f.delete() }
    }
}
