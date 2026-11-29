package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * The equalizer, done by mpv's audio filters (FFmpeg's): a 10-band graphic EQ with presets, or a
 * parametric headphone EQ pasted from AutoEq / Equalizer APO / PEQdB ("Preamp: -6 dB",
 * "Filter 1: ON PK Fc 105 Hz Gain -3.4 dB Q 0.70", LSC/HSC shelves). Off in bit-perfect mode,
 * where nothing may touch the sound.
 */
object Equalizer {
    val bands = listOf(32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

    enum class Preset(val label: String, val gains: List<Double>) {
        Flat("Flat", List(10) { 0.0 }),
        BassBoost("Bass Boost", listOf(6.0, 5.0, 4.0, 2.0, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0)),
        TrebleBoost("Treble Boost", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 2.0, 3.5, 4.5, 5.0)),
        VShape("V-Shape", listOf(4.0, 3.0, 1.5, 0.0, -1.5, -1.5, 0.0, 1.5, 3.0, 4.0)),
        Vocal("Vocal", listOf(-2.0, -1.5, -1.0, 1.0, 3.0, 3.0, 2.0, 1.0, 0.0, -1.0)),
        Loudness("Loudness", listOf(5.0, 4.0, 2.0, 0.0, -1.0, -1.0, 0.0, 1.5, 3.5, 4.5)),
    }

    @Serializable
    data class Filter(val type: String, val freq: Double, val gain: Double, val q: Double)

    var enabled by mutableStateOf(Prefs.bool("eqOn", false))
        private set
    /** "graphic" or "parametric". */
    var mode by mutableStateOf(Prefs.string("eqMode") ?: "graphic")
        private set
    var gains by mutableStateOf(Prefs.string("eqGains")?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 10 } ?: List(10) { 0.0 })
        private set
    var preamp by mutableStateOf(Prefs.double("eqPreamp", 0.0))
        private set
    var filters by mutableStateOf(Files.load(ListSerializer(Filter.serializer()), "peq.json") ?: emptyList())
        private set
    var profileName by mutableStateOf(Prefs.string("eqProfile") ?: "")
        private set

    fun changeEnabled(on: Boolean) { enabled = on; Prefs.set("eqOn", on); Player.applyAudioSettings() }
    fun changeMode(m: String) { mode = m; Prefs.set("eqMode", m); Player.applyAudioSettings() }
    fun setGain(i: Int, g: Double) {
        gains = gains.toMutableList().also { it[i] = g.coerceIn(-12.0, 12.0) }
        Prefs.set("eqGains", gains.joinToString(","))
        Player.applyAudioSettings()
    }
    fun usePreset(p: Preset) { gains = p.gains; Prefs.set("eqGains", gains.joinToString(",")); Player.applyAudioSettings() }

    /** Reads an AutoEq / Equalizer APO / PEQdB text. Returns how many filters it found. */
    fun importParametric(text: String, name: String): Int {
        val found = ArrayList<Filter>()
        var pre = 0.0
        val num = Regex("""-?\d+(\.\d+)?""")
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("Preamp", ignoreCase = true)) {
                pre = num.find(line)?.value?.toDoubleOrNull() ?: 0.0
                continue
            }
            if (!line.startsWith("Filter", ignoreCase = true) || !line.contains(" ON ", ignoreCase = true)) continue
            val type = when {
                Regex("""\bLSC?\b""").containsMatchIn(line) -> "lowshelf"
                Regex("""\bHSC?\b""").containsMatchIn(line) -> "highshelf"
                Regex("""\bPK\b""").containsMatchIn(line) -> "peak"
                else -> continue
            }
            fun after(word: String) = Regex("""$word\s+(-?\d+(\.\d+)?)""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)?.toDoubleOrNull()
            val fc = after("Fc") ?: continue
            val gain = after("Gain") ?: 0.0
            val q = after("Q") ?: 0.707
            found += Filter(type, fc, gain, q)
        }
        if (found.isEmpty()) return 0
        filters = found
        preamp = pre
        profileName = name
        Files.save(found, ListSerializer(Filter.serializer()), "peq.json")
        Prefs.set("eqPreamp", pre)
        Prefs.set("eqProfile", name)
        changeMode("parametric")
        return found.size
    }

    /** mpv's audio filter chain for the current settings ("" for none). */
    fun filterChain(): String {
        if (!enabled) return ""
        val parts = ArrayList<String>()
        if (mode == "parametric" && filters.isNotEmpty()) {
            if (preamp != 0.0) parts += "volume=${preamp}dB"
            for (f in filters) parts += when (f.type) {
                "lowshelf" -> "lowshelf=f=${f.freq}:g=${f.gain}:t=q:w=${f.q}"
                "highshelf" -> "highshelf=f=${f.freq}:g=${f.gain}:t=q:w=${f.q}"
                else -> "equalizer=f=${f.freq}:t=q:w=${f.q}:g=${f.gain}"
            }
        } else {
            val max = gains.maxOrNull() ?: 0.0
            if (gains.all { it == 0.0 }) return ""
            // Headroom so boosts don't clip.
            if (max > 0) parts += "volume=-${max}dB"
            bands.forEachIndexed { i, f -> if (gains[i] != 0.0) parts += "equalizer=f=$f:t=o:w=1:g=${gains[i]}" }
        }
        return if (parts.isEmpty()) "" else "lavfi=[" + parts.joinToString(",") + "]"
    }
}
