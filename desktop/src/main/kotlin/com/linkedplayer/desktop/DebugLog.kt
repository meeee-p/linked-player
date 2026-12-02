package com.linkedplayer.desktop

import com.linkedplayer.shared.DebugText
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The debug log: errors and warnings, one line each, in %APPDATA%\Linked Player\debug.log, kept
 * for a week (3,000 lines at most), secrets taken out (shared [DebugText], like the phones).
 * Settings → About → Copy debug log.
 */
object DebugLog {
    private val file get() = File(Files.dir, "debug.log")
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "debug-log").apply { isDaemon = true } }
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var writes = 0

    fun info(area: String, message: String) = add('I', area, message, null)
    fun warn(area: String, message: String, error: Throwable? = null) = add('W', area, message, error)
    fun error(area: String, message: String, error: Throwable? = null) = add('E', area, message, error)

    private fun add(level: Char, area: String, message: String, error: Throwable?) {
        val text = if (error == null) message else "$message (${error.javaClass.simpleName}: ${error.message ?: ""})"
        val line = DebugText.line(synchronized(stamp) { stamp.format(Date()) }, level, area, text)
        writer.execute {
            runCatching {
                file.appendText(line + "\n")
                if (++writes % 200 == 1) {
                    val oldest = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - DebugText.MAX_DAYS * 86_400_000L))
                    val lines = file.readLines()
                    val kept = DebugText.trim(lines, oldest)
                    if (kept.size != lines.size) file.writeText(kept.joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    fun text(): String {
        val body = runCatching { writer.submit<String> { if (file.exists()) file.readText() else "" }.get() }.getOrDefault("")
        return "== Linked Player for Windows ${BuildInfo.VERSION} (build ${BuildInfo.BUILD}) · ${System.getProperty("os.name")} ${System.getProperty("os.version")} ==\n" +
            body.ifBlank { "(nothing logged)\n" }
    }

    fun clear() { writer.execute { runCatching { file.writeText("") } } }
}
