package com.linkedplayer.app.server

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Text made small enough for a playlist's description on the server. (Apple's Compression framework reads the same.) */
object Packed {
    /** [prefix] + base64(raw DEFLATE([text])): small enough for a playlist description. */
    fun pack(prefix: String, text: String): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(raw)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return prefix + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** The text [pack] packed. */
    fun unpack(prefix: String, text: String): String {
        val bytes = Base64.decode(text.removePrefix(prefix), Base64.NO_WRAP)
        val inflater = Inflater(true)
        inflater.setInput(bytes)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inflater.end()
        return out.toString("UTF-8")
    }
}
