package com.linkedplayer.app.common

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal const val USER_AGENT = "LinkedPlayer/1.0 (Android)"

/**
 * One web request: hands the open connection to [read] and always closes it. With a [body] it's a
 * POST. [read] looks at the answer's code itself. Blocks; call off the main thread.
 */
internal fun <T> webRequest(
    url: String,
    body: String? = null,
    bodyType: String = "application/x-www-form-urlencoded; charset=UTF-8",
    userAgent: String = USER_AGENT,
    connectMs: Int = 15_000,
    readMs: Int = 20_000,
    read: (HttpURLConnection) -> T,
): T {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = connectMs
        connection.readTimeout = readMs
        connection.setRequestProperty("User-Agent", userAgent)
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", bodyType)
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        return read(connection)
    } finally {
        connection.disconnect()
    }
}

internal val HttpURLConnection.worked: Boolean get() = responseCode in 200..299

/** The answer's text. */
internal fun HttpURLConnection.text(): String = inputStream.bufferedReader().use { it.readText() }

internal fun urlEncoded(text: String): String = URLEncoder.encode(text, "UTF-8")

/** "a=1&b=2", for an address or a form. */
internal fun query(params: List<Pair<String, String>>): String = params.joinToString("&") { (name, value) -> urlEncoded(name) + "=" + urlEncoded(value) }

internal fun md5(text: String): String =
    MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

// ---- Reading JSON ----

/** The objects in a list; none when there's no list. */
internal fun JSONArray?.objects(): List<JSONObject> = this?.let { (0 until length()).mapNotNull(::optJSONObject) }.orEmpty()

internal fun JSONArray?.strings(): List<String> = this?.let { (0 until length()).map(::getString) }.orEmpty()

internal fun JSONArray?.longs(): List<Long> = this?.let { (0 until length()).map(::getLong) }.orEmpty()

/** The text at [name], or null when it's missing or blank. */
internal fun JSONObject.text(name: String): String? = optString(name).ifBlank { null }

// ---- Files ----

/** Writes the whole file or, when that fails, leaves the old one: never half of one. Returns whether it worked. */
internal fun File.replaceText(text: String): Boolean {
    val tmp = File("$path.tmp")
    tmp.writeText(text)
    return tmp.renameTo(this)
}
