package com.linkedplayer.app.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.util.LruCache
import com.linkedplayer.app.library.ArtLoader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A tiny web server on the phone that a DLNA player fetches songs and covers from while you cast
 * to it. Phone songs and downloads are read straight from the phone; streamed songs are passed
 * through from the music server (the player can't reach it over Tailscale itself).
 *
 * Addresses carry a random key, so other devices on the Wi-Fi can't browse your library.
 */
class LanServer(
    private val context: Context,
    /** Where a song's audio is (a phone/download URI or the server stream), and its type. */
    private val sourceFor: (Long) -> Source?,
) {
    class Source(val uri: Uri, val mime: String)

    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val key = UUID.randomUUID().toString().replace("-", "").take(16)
    private var host = ""
    val port: Int get() = server?.localPort ?: 0
    val running: Boolean get() = server?.isClosed == false

    private val art = LruCache<Long, ByteArray>(8)

    /** Starts listening on [address] (the phone's Wi-Fi address). */
    @Synchronized
    fun start(address: InetAddress): Boolean {
        if (running && host == address.hostAddress) return true
        stop()
        return try {
            val socket = ServerSocket(0, 50, address)
            server = socket
            host = address.hostAddress ?: return false
            val threads = Executors.newCachedThreadPool()
            pool = threads
            Thread({
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (e: Exception) { break }
                    threads.execute { handle(client) }
                }
            }, "lan-server").apply { isDaemon = true }.start()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start", e)
            false
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        pool?.shutdownNow()
        pool = null
    }

    fun songUrl(songId: Long, suffix: String): String = "http://$host:$port/song/$songId.$suffix?k=$key"

    fun artUrl(songId: Long): String = "http://$host:$port/art/$songId.jpg?k=$key"

    // ---- Requests ----

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = s.getInputStream()
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    // A real player sends a handful of headers; endless ones would only fill memory.
                    if (headers.size >= 64) return
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val target = parts[1]
                val out = s.getOutputStream()
                val path = target.substringBefore('?')
                val query = target.substringAfter('?', "")
                if (!query.split('&').contains("k=$key")) return status(out, 403, "Forbidden")
                val id = path.substringAfterLast('/').substringBefore('.').toLongOrNull() ?: return status(out, 404, "Not Found")
                when {
                    path.startsWith("/song/") -> serveSong(out, method, id, headers["range"])
                    path.startsWith("/art/") -> serveArt(out, method, id)
                    else -> status(out, 404, "Not Found")
                }
            } catch (e: Exception) {
                // The player often closes the connection early (seeking, skipping): that's fine.
            }
        }
    }

    private fun serveSong(out: OutputStream, method: String, id: Long, range: String?) {
        val source = sourceFor(id) ?: return status(out, 404, "Not Found")
        val scheme = source.uri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") return proxy(out, method, source, range)

        val afd = context.contentResolver.openAssetFileDescriptor(source.uri, "r") ?: return status(out, 404, "Not Found")
        afd.use {
            var length = it.length
            if (length < 0) length = it.parcelFileDescriptor.statSize
            val (start, end) = parseRange(range, length)
            val partial = range != null && start != null
            val from = start ?: 0L
            val to = end ?: (length - 1)
            if (length > 0 && from >= length) {
                writeHead(out, 416, "Range Not Satisfiable", listOf("Content-Range" to "bytes */$length"))
                return
            }
            val count = to - from + 1
            val head = mutableListOf(
                "Content-Type" to source.mime,
                "Content-Length" to count.toString(),
                "Accept-Ranges" to "bytes",
            )
            head.addAll(dlnaHeaders())
            if (partial) head.add("Content-Range" to "bytes $from-$to/$length")
            writeHead(out, if (partial) 206 else 200, if (partial) "Partial Content" else "OK", head)
            if (method == "HEAD") return
            it.createInputStream().use { inp ->
                skipFully(inp, from)
                copy(inp, out, count)
            }
        }
    }

    /** Passes a server stream through, keeping the player's byte range so seeking works. */
    private fun proxy(out: OutputStream, method: String, source: Source, range: String?) {
        val conn = URL(source.uri.toString()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.requestMethod = if (method == "HEAD") "HEAD" else "GET"
            if (range != null) conn.setRequestProperty("Range", range)
            val code = conn.responseCode
            if (code !in 200..299) return status(out, 502, "Bad Gateway")
            val head = mutableListOf(
                "Content-Type" to (conn.contentType?.takeIf { it.startsWith("audio") } ?: source.mime),
                "Accept-Ranges" to "bytes",
            )
            head.addAll(dlnaHeaders())
            conn.getHeaderField("Content-Length")?.let { head.add("Content-Length" to it) }
            conn.getHeaderField("Content-Range")?.let { head.add("Content-Range" to it) }
            writeHead(out, code, if (code == 206) "Partial Content" else "OK", head)
            if (method == "HEAD") return
            conn.inputStream.use { inp -> copy(inp, out, Long.MAX_VALUE) }
        } finally {
            conn.disconnect()
        }
    }

    private fun serveArt(out: OutputStream, method: String, id: Long) {
        val bytes = art.get(id) ?: run {
            val bmp = runCatching { ArtLoader.load(context, id, 600) }.getOrNull() ?: return status(out, 404, "Not Found")
            val buf = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, buf)
            buf.toByteArray().also { art.put(id, it) }
        }
        writeHead(out, 200, "OK", listOf("Content-Type" to "image/jpeg", "Content-Length" to bytes.size.toString()))
        if (method != "HEAD") out.write(bytes)
        out.flush()
    }

    // ---- HTTP bits ----

    private fun dlnaHeaders() = listOf(
        "transferMode.dlna.org" to "Streaming",
        "contentFeatures.dlna.org" to "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
    )

    private fun status(out: OutputStream, code: Int, text: String) {
        writeHead(out, code, text, listOf("Content-Length" to "0"))
    }

    private fun writeHead(out: OutputStream, code: Int, text: String, headers: List<Pair<String, String>>) {
        val sb = StringBuilder("HTTP/1.1 $code $text\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    /** "bytes=100-" or "bytes=100-199" → start and end (inclusive). */
    private fun parseRange(range: String?, length: Long): Pair<Long?, Long?> {
        val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) } ?: return null to null
        val a = m.groupValues[1].toLongOrNull()
        val b = m.groupValues[2].toLongOrNull()
        return when {
            a != null -> a to (b?.coerceAtMost(length - 1) ?: (length - 1))
            b != null -> (length - b).coerceAtLeast(0) to (length - 1) // the last b bytes
            else -> null to null
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun skipFully(input: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() == -1) return
                left--
            } else left -= skipped
        }
    }

    private fun copy(input: InputStream, out: OutputStream, max: Long) {
        val buf = ByteArray(64 * 1024)
        var left = max
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
        out.flush()
    }

    companion object {
        private const val TAG = "LanServer"
    }
}
