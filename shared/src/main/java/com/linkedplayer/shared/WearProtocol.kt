package com.linkedplayer.shared

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * How the phone app and the watch app talk (Wear OS Data Layer), in one place so the two sides
 * can't drift apart. Paths starting /linked/ are answered by the phone (WearBridge); paths
 * starting /linked-watch/ by the watch (WatchListener).
 */
object WearPaths {
    // Phone answers (requests from the watch remote)
    const val BROWSE = "/linked/browse"
    const val PLAY = "/linked/play"
    const val CONTROL = "/linked/control"
    const val STATE = "/linked/state"
    const val ART = "/linked/art"
    // Phone answers (the watch's own playback)
    const val WATCH_FAVORITES = "/linked/watchfav"
    const val WATCH_PLAYS = "/linked/watchplays"
    /** Message: what the watch is playing on its own. */
    const val WATCH_STATE = "/linked/watchstate"
    // Phone answers (channels for syncing music to the watch)
    const val SYNC_MANIFEST = "/linked/watch/manifest"
    const val SYNC_FILE_PREFIX = "/linked/watch/file/"

    // Watch answers
    const val WATCH_SYNC_NOW = "/linked-watch/sync"
    const val WATCH_CLEAR_CACHE = "/linked-watch/clearcache"
    const val WATCH_GET_STATE = "/linked-watch/state"
    const val WATCH_CONTROL = "/linked-watch/control"
    /** Request: the watch's debug log (the newest part, as text), for the phone's Copy debug log. */
    const val WATCH_GET_LOG = "/linked-watch/log"
}

/**
 * Framed transfers over a channel: blocks of [length ≤ 64 KB][bytes], then 0 when complete, or
 * -1 and a reason when not, so a cut-off transfer is never mistaken for a whole one.
 * The sender ends by closing its stream (never the channel, which can drop data still in flight).
 */
object Framing {
    const val BLOCK = 64 * 1024

    /** Sends everything from [input], then the "complete" mark. */
    fun send(input: InputStream, out: OutputStream) {
        val data = DataOutputStream(out)
        val buf = ByteArray(BLOCK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            data.writeInt(n)
            data.write(buf, 0, n)
        }
        data.writeInt(0)
        data.flush()
    }

    fun send(bytes: ByteArray, out: OutputStream) = send(bytes.inputStream(), out)

    /** Ends a transfer as failed, with a reason the other side can show. */
    fun fail(out: OutputStream, reason: String) {
        runCatching {
            val data = DataOutputStream(out)
            data.writeInt(-1)
            data.writeUTF(reason.take(200))
            data.flush()
        }
    }

    /** Reads a framed transfer into [out]. Throws with a readable reason unless it's complete. */
    fun receive(input: InputStream, out: OutputStream) {
        val data = DataInputStream(input)
        val buf = ByteArray(BLOCK)
        while (true) {
            val n = try {
                data.readInt()
            } catch (e: EOFException) {
                throw IllegalStateException("The connection to the phone dropped. Try again.")
            }
            if (n == 0) return
            if (n < 0) throw IllegalStateException(runCatching { data.readUTF() }.getOrNull() ?: "The phone couldn't send it.")
            val block = if (n <= buf.size) buf else ByteArray(n)
            data.readFully(block, 0, n)
            out.write(block, 0, n)
        }
    }
}
