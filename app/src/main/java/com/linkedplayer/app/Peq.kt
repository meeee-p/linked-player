package com.linkedplayer.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One parametric EQ filter. [type]: PK (peak), LSC/HSC (low/high shelf), LP/HP (low/high pass), BP, NO (notch). */
data class PeqFilter(
    val type: String,
    val freq: Double,
    val gain: Double,
    val q: Double,
    val enabled: Boolean = true,
) {
    val label: String
        get() {
            val name = when (type) {
                "PK" -> "Peak"; "LSC" -> "Low shelf"; "HSC" -> "High shelf"
                "LP" -> "Low pass"; "HP" -> "High pass"; "BP" -> "Band pass"; "NO" -> "Notch"
                else -> type
            }
            val f = if (freq >= 1000) "%.2f kHz".format(freq / 1000) else "%.0f Hz".format(freq)
            val g = if (type in setOf("PK", "LSC", "HSC")) " · %+.1f dB".format(gain) else ""
            return "$name · $f$g · Q %.2f".format(q)
        }
}

/** A parametric headphone EQ, e.g. imported from PEQdB or AutoEq. */
data class PeqProfile(
    val id: String,
    val name: String,
    val preamp: Double,
    val filters: List<PeqFilter>,
    val source: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("preamp", preamp).put("source", source)
        .put("filters", JSONArray(filters.map {
            JSONObject().put("type", it.type).put("f", it.freq).put("g", it.gain).put("q", it.q).put("on", it.enabled)
        }))

    companion object {
        fun fromJson(o: JSONObject): PeqProfile {
            val arr = o.optJSONArray("filters") ?: JSONArray()
            return PeqProfile(
                id = o.getString("id"),
                name = o.optString("name", "Headphone EQ"),
                preamp = o.optDouble("preamp", 0.0),
                source = o.optString("source", ""),
                filters = (0 until arr.length()).map { i ->
                    val f = arr.getJSONObject(i)
                    PeqFilter(f.getString("type"), f.getDouble("f"), f.optDouble("g", 0.0), f.optDouble("q", 0.707), f.optBoolean("on", true))
                },
            )
        }
    }
}

/** Frequency response of parametric filters (RBJ "Audio EQ Cookbook" biquads at 48 kHz). */
object PeqMath {
    private const val FS = 48_000.0

    /** 64 points from 20 Hz to 20 kHz, evenly spaced on a log scale: the bands used to play a parametric EQ. */
    val CENTERS: List<Double> = List(64) { i -> 20.0 * 1000.0.pow(i / 63.0) }

    fun filterDb(f: PeqFilter, freq: Double): Double {
        if (!f.enabled || f.freq <= 0 || f.freq >= FS / 2) return 0.0
        val a = 10.0.pow(f.gain / 40.0)
        val w0 = 2 * PI * f.freq / FS
        val cw = cos(w0)
        val q = if (f.q > 0) f.q else 0.707
        val alpha = sin(w0) / (2 * q)
        val sa = 2 * sqrt(a) * alpha
        val (b, aCoef) = when (f.type) {
            "PK" -> doubleArrayOf(1 + alpha * a, -2 * cw, 1 - alpha * a) to doubleArrayOf(1 + alpha / a, -2 * cw, 1 - alpha / a)
            "LSC" -> doubleArrayOf(a * ((a + 1) - (a - 1) * cw + sa), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - sa)) to
                doubleArrayOf((a + 1) + (a - 1) * cw + sa, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sa)
            "HSC" -> doubleArrayOf(a * ((a + 1) + (a - 1) * cw + sa), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - sa)) to
                doubleArrayOf((a + 1) - (a - 1) * cw + sa, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sa)
            "LP" -> doubleArrayOf((1 - cw) / 2, 1 - cw, (1 - cw) / 2) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
            "HP" -> doubleArrayOf((1 + cw) / 2, -(1 + cw), (1 + cw) / 2) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
            "BP" -> doubleArrayOf(alpha, 0.0, -alpha) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
            "NO" -> doubleArrayOf(1.0, -2 * cw, 1.0) to doubleArrayOf(1 + alpha, -2 * cw, 1 - alpha)
            else -> return 0.0
        }
        val w = 2 * PI * freq / FS
        fun mag2(c: DoubleArray): Double {
            val re = c[0] + c[1] * cos(w) + c[2] * cos(2 * w)
            val im = -c[1] * sin(w) - c[2] * sin(2 * w)
            return re * re + im * im
        }
        return 10 * log10(mag2(b) / mag2(aCoef))
    }

    fun responseDb(filters: List<PeqFilter>, freq: Double): Double = filters.sumOf { filterDb(it, freq) }

    fun curve(filters: List<PeqFilter>): List<Float> = CENTERS.map { responseDb(filters, it).toFloat() }
}

class PeqImportException(message: String) : Exception(message)

/** Reads parametric EQ presets: PEQdB, AutoEq, Equalizer APO and REW text, and PEQdB JSON. */
object PeqImport {
    private val filterLine = Regex(
        """Filter\s*\d*\s*:?\s*(ON|OFF)?\s*([A-Za-z]+(?:\s*(?:6|12)\s*dB)?)\s+Fc\s+([\d.,]+)\s*(k?)Hz(?:\s+Gain\s+([+-]?[\d.,]+)\s*dB)?(?:\s+(Q|BW\s*Oct)\s+([\d.,]+))?""",
        RegexOption.IGNORE_CASE
    )
    private val preampLine = Regex("""Preamp\s*:?\s*([+-]?[\d.,]+)\s*dB""", RegexOption.IGNORE_CASE)

    private fun num(s: String) = s.replace(',', '.').toDoubleOrNull()

    private fun type(token: String): String? = when (token.uppercase().replace(" ", "")) {
        "PK", "PEQ", "MODAL" -> "PK"
        "LS", "LSC", "LSQ", "LS6DB", "LS12DB" -> "LSC"
        "HS", "HSC", "HSQ", "HS6DB", "HS12DB" -> "HSC"
        "LP", "LPQ" -> "LP"
        "HP", "HPQ" -> "HP"
        "BP" -> "BP"
        "NO", "NOTCH" -> "NO"
        else -> null
    }

    /** Parses [text] (a file's contents or pasted text) into a profile named [name]. */
    fun parse(text: String, name: String): PeqProfile {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw PeqImportException("There's nothing to import.")
        if (trimmed.startsWith("{")) return parseJson(JSONObject(trimmed), name)
        if (trimmed.contains("GraphicEQ:")) {
            throw PeqImportException("This is a GraphicEQ preset. Export the parametric version (ParametricEQ.txt) instead.")
        }
        return parseText(trimmed, name)
    }

    fun parseText(text: String, name: String, source: String = "Imported"): PeqProfile {
        var preamp = 0.0
        val filters = ArrayList<PeqFilter>()
        for (line in text.lines()) {
            preampLine.find(line)?.let { m -> preamp = num(m.groupValues[1]) ?: 0.0 }
            val m = filterLine.find(line) ?: continue
            val t = type(m.groupValues[2]) ?: continue
            var fc = num(m.groupValues[3]) ?: continue
            if (m.groupValues[4].equals("k", ignoreCase = true)) fc *= 1000
            val gain = num(m.groupValues[5]) ?: 0.0
            var q = 0.707
            if (m.groupValues[7].isNotEmpty()) {
                val v = num(m.groupValues[7]) ?: 0.707
                q = if (m.groupValues[6].uppercase().startsWith("BW")) {
                    val bw = 2.0.pow(v)
                    sqrt(bw) / (bw - 1) // bandwidth in octaves -> Q
                } else v
            }
            val on = !m.groupValues[1].equals("OFF", ignoreCase = true)
            if (!on && gain == 0.0 && t == "PK") continue // padding
            if (fc > 0) filters.add(PeqFilter(t, fc, gain, q, on))
        }
        if (filters.isEmpty()) throw PeqImportException("No EQ filters found. Use a PEQdB, AutoEq or Equalizer APO parametric preset.")
        return PeqProfile(LibraryStore.newId(), name, preamp, filters, source)
    }

    /** PEQdB JSON: {"filters":[{"type":"PK","f0":…,"gain":…,"Q":…}], "apo":{"10":"Preamp…"}, "gain":…} */
    fun parseJson(json: JSONObject, name: String, source: String = "PEQdB"): PeqProfile {
        val arr = json.optJSONArray("filters") ?: throw PeqImportException("This file isn't a PEQdB preset.")
        val filters = (0 until arr.length()).mapNotNull { i ->
            val f = arr.getJSONObject(i)
            val fc = f.optDouble("f0", f.optDouble("freq", Double.NaN))
            val t = type(f.optString("type", "PK")) ?: return@mapNotNull null
            if (fc.isNaN() || fc <= 0) return@mapNotNull null
            PeqFilter(t, fc, f.optDouble("gain", 0.0), f.optDouble("Q", f.optDouble("q", 0.707)))
        }
        if (filters.isEmpty()) throw PeqImportException("No EQ filters found in this preset.")
        // Preamp: from the bundled APO text with the most bands, else minus the peak boost.
        var preamp = 0.0
        val apo = json.optJSONObject("apo")
        val bestKey = apo?.keys()?.asSequence()?.mapNotNull { it.toIntOrNull() }?.maxOrNull()
        if (apo != null && bestKey != null) {
            preampLine.find(apo.optString(bestKey.toString()))?.let { preamp = num(it.groupValues[1]) ?: 0.0 }
        } else {
            val g = json.optDouble("gain", 0.0)
            if (g > 0) preamp = -g
        }
        return PeqProfile(LibraryStore.newId(), name, preamp, filters, source)
    }
}

/**
 * PEQdB online search. Uses the same JSON that the peqdb.com website itself loads; it isn't an
 * official public API, so it could change.
 */
object PeqdbClient {
    data class Entry(val model: String, val reviewer: String, val variant: String) {
        val subtitle: String get() = if (variant.isBlank() || variant == reviewer) reviewer else "$reviewer · $variant"
    }

    @Volatile
    private var cached: List<Entry>? = null

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "LinkedPlayer/1.0 (Android)")
    }

    /** Every headphone and IEM PEQdB has a preset for. Blocks. */
    fun entries(): List<Entry> {
        cached?.let { return it }
        val conn = open("https://peqdb.com/opt-v3/lists")
        val text = try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val phones = JSONObject(text).optJSONObject("phones") ?: throw IOException("Unexpected reply from PEQdB")
        val out = ArrayList<Entry>()
        for (model in phones.keys()) {
            val reviewers = phones.optJSONObject(model) ?: continue
            for (reviewer in reviewers.keys()) {
                val variants = reviewers.optJSONArray(reviewer)
                if (variants == null || variants.length() == 0) out.add(Entry(model, reviewer, ""))
                else for (i in 0 until variants.length()) out.add(Entry(model, reviewer, variants.optString(i)))
            }
        }
        out.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.model })
        cached = out
        return out
    }

    /** Downloads the EQ preset for one headphone. Blocks. */
    fun preset(entry: Entry): PeqProfile {
        val conn = open("https://peqdb.com/opt-v3/preset")
        val text = try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject()
                .put("phone", JSONArray().put(entry.model).put(entry.reviewer).put(entry.variant))
                .put("measurement", JSONObject.NULL)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        return PeqImport.parseJson(JSONObject(text), "${entry.model} · ${entry.subtitle}")
    }
}
