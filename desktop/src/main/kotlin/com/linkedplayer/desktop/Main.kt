package com.linkedplayer.desktop

import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

fun main() {
    // A crash is written down and shown (with Copy) the next time the app starts.
    Thread.setDefaultUncaughtExceptionHandler { _, e ->
        val text = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
        runCatching { File(Files.dir, "last_crash.txt").writeText(text.take(20_000)) }
        runCatching { DebugLog.error("crash", text.take(500)) }
    }
    DebugLog.info("app", "Started: server " + (if (App.server == null) "not set up" else "connected") +
        ", output " + (if (Prefs.bool("bitPerfect", false)) "bit-perfect" else "shared") + ", ${App.musicFolders.size} music folders")
    App.start()
    Player.start()
    MediaKeys.start()

    application {
        val state = rememberWindowState(
            size = DpSize(Prefs.double("winW", 1280.0).dp, Prefs.double("winH", 820.0).dp),
            placement = if (Prefs.bool("winMax", false)) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = WindowPosition.PlatformDefault,
        )
        Window(
            onCloseRequest = {
                Prefs.set("winW", state.size.width.value.toDouble())
                Prefs.set("winH", state.size.height.value.toDouble())
                Prefs.set("winMax", state.placement == WindowPlacement.Maximized)
                Player.shutdown()
                exitApplication()
            },
            state = state,
            title = Player.current?.let { "${it.title} · ${it.artist}" } ?: "Linked Player",
            icon = painterResource("icon.png"),
        ) {
            Player.minimized = state.isMinimized
            window.minimumSize = java.awt.Dimension(900, 600)
            AppWindow(window)
        }
    }
}
