package com.linkedplayer.app.player

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.content.edit
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Song
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan
import org.json.JSONArray
import org.json.JSONObject

/** Loudness reference used by ReplayGain 2.0: songs are leveled toward -18 LUFS. */
const val REFERENCE_LUFS = -18.0

/**
 * Measures integrated loudness (EBU R128 / ITU-R BS.1770): K-weighting filter, 400 ms blocks
 * every 100 ms, an absolute gate at -70 LUFS and a relative gate 10 LU below the mean.
 */
class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        private var z1 = 0.0
        private var z2 = 0.0
        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    // Two filter stages per channel: a high shelf (head effects) and a high pass (RLB weighting).
    private val shelf = Array(channels) { highShelf() }
    private val highPass = Array(channels) { highPass() }

    private val segmentLength = sampleRate / 10 // 100 ms
    private var segmentPos = 0
    private val segmentSum = DoubleArray(channels)
    private val segments = ArrayList<Double>() // weighted mean square of each 100 ms segment
    var frames = 0L
        private set

    private fun highShelf(): Biquad {
        val f0 = 1681.974450955533
        val gainDb = 3.999843853973347
        val q = 0.7071752369554196
        val k = tan(PI * f0 / sampleRate)
        val vh = 10.0.pow(gainDb / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val a0 = 1.0 + k / q + k * k
        return Biquad(
            b0 = (vh + vb * k / q + k * k) / a0,
            b1 = 2.0 * (k * k - vh) / a0,
            b2 = (vh - vb * k / q + k * k) / a0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0,
        )
    }

    private fun highPass(): Biquad {
        val f0 = 38.13547087602444
        val q = 0.5003270373238773
        val k = tan(PI * f0 / sampleRate)
        val a0 = 1.0 + k / q + k * k
        return Biquad(
            b0 = 1.0, b1 = -2.0, b2 = 1.0,
            a1 = 2.0 * (k * k - 1.0) / a0,
            a2 = (1.0 - k / q + k * k) / a0,
        )
    }

    /** Adds one frame: one sample per channel, in the range -1..1. */
    fun addFrame(frame: DoubleArray) {
        for (c in 0 until channels) {
            val y = highPass[c].process(shelf[c].process(frame[c]))
            segmentSum[c] += y * y
        }
        frames++
        if (++segmentPos == segmentLength) {
            var weighted = 0.0
            for (c in 0 until channels) {
                // Surround channels (in 5.1 order) count a bit more; the LFE channel isn't measured.
                val w = when {
                    channels >= 6 && c == 3 -> 0.0
                    channels >= 5 && c >= 4 -> 1.41
                    else -> 1.0
                }
                weighted += w * segmentSum[c] / segmentLength
                segmentSum[c] = 0.0
            }
            segments.add(weighted)
            segmentPos = 0
        }
    }

    /** Integrated loudness in LUFS, or null if the audio was too short or silent. */
    fun integrated(): Double? {
        if (segments.size < 4) return null
        val blocks = DoubleArray(segments.size - 3) { i ->
            (segments[i] + segments[i + 1] + segments[i + 2] + segments[i + 3]) / 4.0
        }
        fun lufs(power: Double) = -0.691 + 10.0 * log10(power)
        val aboveAbsolute = blocks.filter { it > 0 && lufs(it) > -70.0 }
        if (aboveAbsolute.isEmpty()) return null
        val relativeGate = lufs(aboveAbsolute.average()) - 10.0
        val gated = aboveAbsolute.filter { lufs(it) > relativeGate }
        if (gated.isEmpty()) return null
        return lufs(gated.average())
    }
}

/** Decodes a song with Android's own decoders and measures its loudness. */
object LoudnessScanner {
    class Result(val lufs: Double, val seconds: Double)

    fun measure(context: Context, song: Song): Result? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, song.uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            var meter = LoudnessMeter(sampleRate, channels)
            var frame = DoubleArray(channels)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = codec.outputFormat
                        val newRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val newChannels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        if (newRate != sampleRate || newChannels != channels) {
                            sampleRate = newRate
                            channels = newChannels
                            meter = LoudnessMeter(sampleRate, channels)
                            frame = DoubleArray(channels)
                        }
                    }
                    outIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.order(ByteOrder.nativeOrder())
                            if (floatPcm) {
                                val floats = buffer.asFloatBuffer()
                                while (floats.remaining() >= channels) {
                                    for (c in 0 until channels) frame[c] = floats.get().toDouble()
                                    meter.addFrame(frame)
                                }
                            } else {
                                val shorts = buffer.asShortBuffer()
                                while (shorts.remaining() >= channels) {
                                    for (c in 0 until channels) frame[c] = shorts.get() / 32768.0
                                    meter.addFrame(frame)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            val lufs = meter.integrated() ?: return null
            return Result(lufs, meter.frames.toDouble() / sampleRate)
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }
}

/** Scanned loudness per song, plus each album's combined loudness. Kept on the phone. */
object LoudnessStore {
    /** [albumLufs] is filled in once every song on the album has been scanned. */
    data class Entry(val lufs: Double, val seconds: Double, val albumLufs: Double? = null) {
        val trackGain: Double get() = REFERENCE_LUFS - lufs
        val albumGain: Double? get() = albumLufs?.let { REFERENCE_LUFS - it }
    }

    private val LOCK = Any()
    @Volatile
    private var cache: Map<Long, Entry>? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("loudness", Context.MODE_PRIVATE)

    fun all(context: Context): Map<Long, Entry> {
        cache?.let { return it }
        synchronized(LOCK) {
            cache?.let { return it }
            val json = try {
                JSONObject(prefs(context).getString("entries", "{}") ?: "{}")
            } catch (e: Exception) {
                JSONObject()
            }
            val map = HashMap<Long, Entry>()
            for (key in json.keys()) {
                val a = json.optJSONArray(key) ?: continue
                val id = key.toLongOrNull() ?: continue
                map[id] = Entry(a.optDouble(0), a.optDouble(1), if (a.isNull(2)) null else a.optDouble(2))
            }
            cache = map
            return map
        }
    }

    fun get(context: Context, songId: Long): Entry? = all(context)[songId]

    fun save(context: Context, entries: Map<Long, Entry>) {
        synchronized(LOCK) {
            val json = JSONObject()
            for ((id, e) in entries) {
                val a = JSONArray().put(e.lufs).put(e.seconds)
                if (e.albumLufs != null) a.put(e.albumLufs) else a.put(JSONObject.NULL)
                json.put(id.toString(), a)
            }
            prefs(context).edit { putString("entries", json.toString()) }
            cache = HashMap(entries)
        }
    }

    /** Album loudness = energy average of its songs, weighted by length. */
    fun withAlbumLoudness(entries: Map<Long, Entry>, albums: List<Album>): Map<Long, Entry> {
        val out = HashMap(entries)
        for (album in albums) {
            val scanned = album.songs.mapNotNull { s -> entries[s.id]?.let { s.id to it } }
            if (scanned.size != album.songs.size || scanned.isEmpty()) continue
            val totalSeconds = scanned.sumOf { it.second.seconds }
            if (totalSeconds <= 0) continue
            val energy = scanned.sumOf { it.second.seconds * 10.0.pow(it.second.lufs / 10.0) } / totalSeconds
            val albumLufs = 10.0 * log10(energy)
            for ((id, e) in scanned) out[id] = e.copy(albumLufs = albumLufs)
        }
        return out
    }
}
