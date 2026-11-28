package com.linkedplayer.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.MediaStore
import kotlin.math.roundToInt

/** How good a file sounds, from best to worst. Drives the badge color. */
enum class QualityTier(val label: String, val explanation: String) {
    Lossless("CD quality or better", "Lossless: every bit of the original recording is kept."),
    High("High quality", "Lossy, but at a bitrate most people can't tell apart from CD."),
    Medium("Medium quality", "Lossy at a middling bitrate. Fine on the go; you may hear it on good headphones."),
    Low("Low quality", "Lossy at 128 kbps MP3 or worse. Cymbals and detail can sound smeared."),
}

/** Technical details of a song's file, for the Now Playing badge. */
data class AudioInfo(
    val codec: String,
    val lossless: Boolean,
    val sampleRate: Int,
    val bitDepth: Int?,
    val channels: Int,
    val kbps: Int?,
    val sizeBytes: Long?,
) {
    val hiRes: Boolean get() = lossless && ((bitDepth ?: 16) > 16 || sampleRate > 48_000)

    /**
     * Lossy formats are compared as "MP3-equivalent" bitrates, since newer codecs sound
     * better at the same bitrate (128 kbps Opus is roughly 256 kbps MP3).
     */
    val mp3EquivalentKbps: Int?
        get() = kbps?.let {
            val factor = when (codec) {
                "Opus" -> 2.0
                "AAC" -> 1.4
                "Vorbis" -> 1.3
                else -> 1.0
            }
            (it * factor).roundToInt()
        }

    val tier: QualityTier
        get() = when {
            lossless -> QualityTier.Lossless
            (mp3EquivalentKbps ?: 0) >= 256 -> QualityTier.High
            (mp3EquivalentKbps ?: 0) > 128 -> QualityTier.Medium
            else -> QualityTier.Low
        }

    private fun khz(rate: Int): String {
        val k = rate / 1000.0
        return if (k == k.toInt().toDouble()) "${k.toInt()} kHz" else "%.1f kHz".format(k)
    }

    /** Short text for the badge. */
    val badge: String
        get() = if (lossless) {
            (if (hiRes) "Hi-Res Lossless" else "Lossless") + " · " +
                (bitDepth?.let { "$it-bit/" } ?: "") + khz(sampleRate)
        } else {
            "$codec · " + (kbps?.let { "$it kbps" } ?: khz(sampleRate))
        }

    /** Compact badge for Now Playing, e.g. "FLAC · 24/96" or "MP3 · 320". The color still shows the quality. */
    val shortBadge: String
        get() {
            val rate = (sampleRate / 1000.0).let { if (it == it.toInt().toDouble()) it.toInt().toString() else "%.1f".format(it) }
            return if (lossless) {
                "$codec · " + (bitDepth?.let { "$it/$rate" } ?: rate)
            } else {
                codec + (kbps?.let { " · $it" } ?: "")
            }
        }

    /** Rows for the details dialog. */
    val details: List<Pair<String, String>>
        get() = listOfNotNull(
            "Format" to codec + if (lossless) " (lossless)" else "",
            "Sample rate" to khz(sampleRate),
            bitDepth?.let { "Bit depth" to "$it-bit" },
            "Channels" to when (channels) { 1 -> "Mono"; 2 -> "Stereo"; else -> "$channels channels" },
            kbps?.let { "Bitrate" to "$it kbps" },
            sizeBytes?.let { "File size" to sizeText(it) },
        )
}

object AudioInfoReader {
    private val cache = HashMap<Long, AudioInfo?>()

    /** Reads the file's format details. Slow-ish: call off the main thread. */
    fun read(context: Context, song: Song): AudioInfo? {
        // Playing the server's better copy (see BetterCopy)? Describe that.
        BetterCopy.streamIdFor(context, song.id)?.let { return remote(context, song.copy(id = it)) }
        if (RemoteLibrary.isRemote(song.id)) {
            // Played from the phone (a matching phone song or a download)? Describe that file.
            val local = Dedup.phoneCopy[song.id]?.let { songUri(it) } ?: Downloads.localUri(context, song.id)
            if (local != null) return try { probe(context, song, local) } catch (e: Exception) { null }
            return remote(context, song)
        }
        synchronized(cache) { if (cache.containsKey(song.id)) return cache[song.id] }
        val info = try {
            probe(context, song)
        } catch (e: Exception) {
            null
        }
        synchronized(cache) { cache[song.id] = info }
        return info
    }

    /** The phone file's own details (not cached; for [BetterCopy.scan]). Blocks. */
    fun probeFile(context: Context, song: Song): AudioInfo? = try { probe(context, song) } catch (e: Exception) { null }

    private fun probe(context: Context, song: Song, uri: android.net.Uri = song.uri): AudioInfo? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val size = fileSize(context, uri)

            val (codec, lossless) = when (mime) {
                "audio/mpeg" -> "MP3" to false
                "audio/mp4a-latm", "audio/aac" -> "AAC" to false
                "audio/opus" -> "Opus" to false
                "audio/vorbis" -> "Vorbis" to false
                "audio/flac" -> "FLAC" to true
                "audio/alac" -> "ALAC" to true
                "audio/raw" -> "WAV" to true
                "audio/x-ms-wma" -> "WMA" to false
                else -> mime.removePrefix("audio/").uppercase() to false
            }

            var bitDepth: Int? = null
            if (mime == "audio/raw" && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                bitDepth = when (format.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                    AudioFormat.ENCODING_PCM_8BIT -> 8
                    AudioFormat.ENCODING_PCM_16BIT -> 16
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                    AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
                    else -> null
                }
            }
            if (format.containsKey("bits-per-sample")) bitDepth = format.getInteger("bits-per-sample")
            if (mime == "audio/flac" && bitDepth == null) bitDepth = flacBitDepth(context, uri)
            if (lossless && bitDepth == null && mime == "audio/raw") bitDepth = 16

            var kbps: Int? = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                format.getInteger(MediaFormat.KEY_BIT_RATE) / 1000
            } else null
            if ((kbps == null || kbps <= 0) && size != null && song.durationMs > 0) {
                kbps = (size * 8 / (song.durationMs / 1000.0) / 1000).roundToInt()
            }

            return AudioInfo(codec, lossless, sampleRate, bitDepth, channels, kbps?.takeIf { it > 0 }, size)
        } finally {
            extractor.release()
        }
    }

    /** A streamed song: the server's file details, or the converted stream if a lower quality is set. */
    private fun remote(context: Context, song: Song): AudioInfo? {
        val t = RemoteLibrary.track(context, song.id) ?: return null
        val suffix = t.suffix.lowercase()
        val codec = when (suffix) {
            "mp3" -> "MP3"; "m4a", "aac", "mp4" -> "AAC"; "opus" -> "Opus"; "ogg", "oga" -> "Vorbis"
            "flac" -> "FLAC"; "alac" -> "ALAC"; "wav" -> "WAV"; "aif", "aiff" -> "AIFF"; "wv" -> "WavPack"; "ape" -> "APE"
            else -> suffix.uppercase()
        }
        val lossless = suffix in setOf("flac", "alac", "wav", "aif", "aiff", "wv", "ape")
        val rate = if (t.sampleRate > 0) t.sampleRate else 44_100
        val quality = RemoteLibrary.currentQuality(context)
        if (quality != StreamQuality.Original && (lossless || t.bitRate > quality.kbps)) {
            return AudioInfo("MP3", false, rate, null, t.channels, quality.kbps, null)
        }
        return AudioInfo(codec, lossless, rate, t.bitDepth.takeIf { it > 0 } ?: (if (lossless) 16 else null), t.channels, t.bitRate.takeIf { it > 0 }, t.size.takeIf { it > 0 })
    }

    private fun fileSize(context: Context, uri: android.net.Uri): Long? = try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { n -> n > 0 } }
    } catch (e: Exception) {
        null
    }

    /** Reads bits per sample from a FLAC file's STREAMINFO header (skipping an ID3 tag if there is one). */
    private fun flacBitDepth(context: Context, uri: android.net.Uri): Int? {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val head = ByteArray(10)
            if (input.read(head) != 10) return null
            var skip = 0L
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                skip = ((head[6].toLong() and 0x7f) shl 21) or ((head[7].toLong() and 0x7f) shl 14) or
                    ((head[8].toLong() and 0x7f) shl 7) or (head[9].toLong() and 0x7f)
                input.skip(skip)
                val rest = ByteArray(42)
                if (input.read(rest) != 42) return null
                rest
            } else {
                val rest = ByteArray(32)
                if (input.read(rest) != 32) return null
                head + rest
            }
        } ?: return null
        if (bytes.size < 26 || String(bytes, 0, 4, Charsets.ISO_8859_1) != "fLaC") return null
        val si = 8 // after "fLaC" and the 4-byte block header
        val b12 = bytes[si + 12].toInt() and 0xff
        val b13 = bytes[si + 13].toInt() and 0xff
        return (((b12 and 0x01) shl 4) or (b13 shr 4)) + 1
    }
}
