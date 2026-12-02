package com.linkedplayer.shared

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The debug log (phone and watch): errors and warnings, one line each, in `filesDir/debug.log`,
 * kept for [DebugText.MAX_DAYS] days / [DebugText.MAX_LINES] lines, secrets taken out
 * ([DebugText.redact]). Settings → About → Copy debug log puts it on the clipboard.
 */
object DebugLog {
    @Volatile private var file: File? = null
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "debug-log").apply { isDaemon = true } }
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var writes = 0

    fun init(context: Context) {
        if (file == null) file = File(context.applicationContext.filesDir, "debug.log")
    }

    fun info(area: String, message: String) = add('I', area, message, null)
    fun warn(area: String, message: String, error: Throwable? = null) = add('W', area, message, error)
    fun error(area: String, message: String, error: Throwable? = null) = add('E', area, message, error)

    private fun add(level: Char, area: String, message: String, error: Throwable?) {
        val f = file ?: return
        val text = if (error == null) message else "$message (${error.javaClass.simpleName}: ${error.message ?: ""})"
        val line = DebugText.line(synchronized(stamp) { stamp.format(Date()) }, level, area, text)
        writer.execute {
            runCatching {
                f.appendText(line + "\n")
                if (++writes % 200 == 1) trim(f)
            }
        }
    }

    private fun trim(f: File) {
        val oldest = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(System.currentTimeMillis() - DebugText.MAX_DAYS * 86_400_000L))
        val lines = f.readLines()
        val kept = DebugText.trim(lines, oldest)
        if (kept.size != lines.size) f.writeText(kept.joinToString("\n", postfix = "\n"))
    }

    /** The whole log, newest last, with a header saying which app and device it came from. */
    fun text(context: Context, app: String): String {
        init(context)
        val f = file
        val body = runCatching { f?.readText().orEmpty() }.getOrDefault("")
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (build ${it.longVersionCode})" }
        }.getOrDefault("?")
        return "== $app $version · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} ==\n" +
            body.ifBlank { "(nothing logged)\n" }
    }

    /** The newest part of the log, at most [maxBytes] (for sending from the watch to the phone). */
    fun tail(context: Context, app: String, maxBytes: Int): String {
        val all = text(context, app)
        if (all.length <= maxBytes) return all
        val cut = all.takeLast(maxBytes)
        return "== $app (newest part only) ==\n" + cut.substringAfter('\n')
    }

    fun clear(context: Context) {
        init(context)
        writer.execute { runCatching { file?.writeText("") } }
    }
}
