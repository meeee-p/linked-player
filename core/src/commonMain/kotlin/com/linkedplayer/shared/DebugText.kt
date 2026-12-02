package com.linkedplayer.shared

/**
 * The debug log's text, the same on every app: one line per event, with secrets taken out so
 * the log can be pasted anywhere. Pure (tested in DebugTextTest); each app keeps its own file.
 */
object DebugText {
    /** Kept: this many lines, at most this many days back. */
    const val MAX_LINES = 3000
    const val MAX_DAYS = 7

    private val secretParams = Regex("""(?i)([?&](?:t|s|p|u|c|token|password|api_key|api_sig|sk|key|session)=)[^&\s"']+""")
    private val urlHost = Regex("""(?i)\b(https?://)[^/\s"'?]+""")
    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b""")
    private val email = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
    private val bearer = Regex("""(?i)(authorization|bearer|cookie)\s*[:=]\s*\S+""")

    /** Passwords, tokens, server addresses, IPs and e-mail addresses become "…" or "<server>". */
    fun redact(text: String): String = text
        .replace(secretParams) { it.groupValues[1] + "…" }
        .replace(urlHost) { it.groupValues[1] + "<server>" }
        .replace(ipv4, "<address>")
        .replace(email, "<e-mail>")
        .replace(bearer) { it.groupValues[1] + ": …" }

    /** "2026-12-02 14:03:07 W player: The stream dropped" (W = warning, E = error, I = info). */
    fun line(timeText: String, level: Char, area: String, message: String): String =
        "$timeText $level $area: " + redact(message).replace('\n', ' ').replace('\r', ' ').take(600)

    /**
     * The lines to keep: the newest [MAX_LINES], none older than [MAX_DAYS] days. Each line starts
     * with its "yyyy-MM-dd" date; [oldestDate] is the first date still kept.
     */
    fun trim(lines: List<String>, oldestDate: String): List<String> =
        lines.filter { it.length < 10 || it.substring(0, 10) >= oldestDate }.takeLast(MAX_LINES)
}
