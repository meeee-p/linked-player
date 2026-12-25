package com.linkedplayer.app.player

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.math.ln
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/** Equalizer settings, shared by the screens and the player service. Saved on the phone. */
object EqSettings {
    val TEN = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val FIFTEEN = listOf(25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000)
    const val MAX_DB = 12f

    /** Presets as (frequency, dB) points; bands in between are interpolated, so they fit 10 or 15 bands. */
    val PRESETS: List<Pair<String, List<Pair<Int, Float>>>> = listOf(
        "Flat" to listOf(1000 to 0f),
        "Bass boost" to listOf(31 to 6f, 62 to 5.5f, 125 to 4f, 250 to 2f, 500 to 0.5f, 1000 to 0f),
        "Treble boost" to listOf(1000 to 0f, 2000 to 1f, 4000 to 3f, 8000 to 5f, 16000 to 6f),
        "Vocal" to listOf(62 to -2f, 250 to -1f, 500 to 1f, 1000 to 3f, 2000 to 3.5f, 4000 to 2.5f, 8000 to 0.5f, 16000 to 0f),
        "Rock" to listOf(31 to 4.5f, 125 to 3f, 500 to -1f, 1000 to -1.5f, 2000 to 0f, 4000 to 2.5f, 8000 to 4f, 16000 to 4.5f),
        "Pop" to listOf(31 to -1f, 125 to 1.5f, 500 to 3f, 1000 to 3.5f, 2000 to 2.5f, 8000 to 0f, 16000 to -0.5f),
        "Electronic" to listOf(31 to 5f, 62 to 4.5f, 250 to 1f, 1000 to -1f, 4000 to 1.5f, 8000 to 3f, 16000 to 4f),
        "Classical" to listOf(31 to 3f, 125 to 2f, 500 to 0f, 2000 to 0f, 8000 to 2f, 16000 to 3f),
        "Late night" to listOf(31 to -3f, 125 to -1.5f, 500 to 1f, 2000 to 2f, 8000 to 0f, 16000 to -2f),
    )

    var enabled by mutableStateOf(false)
        private set
    var bandCount by mutableIntStateOf(10)
        private set
    private var gains10 by mutableStateOf(List(10) { 0f })
    private var gains15 by mutableStateOf(List(15) { 0f })
    var preset by mutableStateOf("Flat")
        private set
    /** Imported headphone EQs (PEQdB, AutoEq…) and which one is in use (null = the graphic EQ). */
    var profiles by mutableStateOf<List<PeqProfile>>(emptyList())
        private set
    var activeProfileId by mutableStateOf<String?>(null)
        private set
    val activeProfile: PeqProfile? get() = profiles.firstOrNull { it.id == activeProfileId }

    /** Remember a separate setup (on/off, curve, headphone EQ) for each output: headphones, DAC, speaker. */
    var perDevice by mutableStateOf(false)
        private set
    /** The output playing now, as shown on screen ("Phone speaker", "WH-1000XM5"…). */
    var deviceName by mutableStateOf("Phone speaker")
        private set
    /** The output playing now; null until the service has said which one it is. */
    private var deviceKey: String? = null
    private var deviceSetups = JSONObject()

    /** Set by the service if this phone can't run the equalizer. */
    var problem by mutableStateOf<String?>(null)

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 28
    val frequencies: List<Int> get() = if (bandCount == 15) FIFTEEN else TEN
    val gains: List<Float> get() = if (bandCount == 15) gains15 else gains10

    /** Called whenever settings change, so the player can update the sound. */
    @Volatile
    var onChange: (() -> Unit)? = null

    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(context)
        enabled = p.getBoolean("enabled", false)
        bandCount = if (p.getInt("bands", 10) == 15) 15 else 10
        gains10 = readGains(p.getString("gains10", null), 10)
        gains15 = readGains(p.getString("gains15", null), 15)
        preset = p.getString("preset", "Flat") ?: "Flat"
        profiles = try {
            val arr = JSONArray(p.getString("profiles", "[]") ?: "[]")
            (0 until arr.length()).map { PeqProfile.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
        activeProfileId = p.getString("activeProfile", null)?.takeIf { id -> profiles.any { it.id == id } }
        perDevice = p.getBoolean("perDevice", false)
        deviceSetups = runCatching { JSONObject(p.getString("devices", "{}") ?: "{}") }.getOrDefault(JSONObject())
    }

    fun changePerDevice(context: Context, on: Boolean) {
        perDevice = on
        save(context)
    }

    /**
     * The output changed (headphones connected, DAC plugged in, back to the speaker). With
     * [perDevice] on, the setup last used on that output comes back; a new output starts with
     * the current setup, which is then remembered for it.
     */
    fun switchDevice(context: Context, key: String, name: String) {
        load(context)
        if (key == deviceKey) { deviceName = name; return }
        deviceKey = key
        deviceName = name
        if (!perDevice) return
        deviceSetups.optJSONObject(key)?.let { setup ->
            enabled = setup.optBoolean("enabled", enabled)
            bandCount = if (setup.optInt("bands", bandCount) == 15) 15 else 10
            gains10 = readGains(setup.optString("gains10", null), 10)
            gains15 = readGains(setup.optString("gains15", null), 15)
            preset = setup.optString("preset", preset)
            activeProfileId = setup.optString("activeProfile", "").takeIf { id -> profiles.any { it.id == id } }
        }
        save(context)
    }

    /** Adds an imported headphone EQ, switches to it and turns the equalizer on. */
    fun addProfile(context: Context, profile: PeqProfile) {
        profiles = profiles + profile
        activeProfileId = profile.id
        enabled = true
        save(context)
    }

    fun selectProfile(context: Context, id: String?) {
        activeProfileId = id
        save(context)
    }

    fun deleteProfile(context: Context, id: String) {
        profiles = profiles.filterNot { it.id == id }
        if (activeProfileId == id) activeProfileId = null
        save(context)
    }

    /**
     * What the player should apply: band centre frequencies, gain per band, and input gain.
     * A headphone EQ is drawn with 64 fine bands so its narrow filters come through accurately.
     */
    fun effectiveBands(): Triple<List<Double>, List<Float>, Float> {
        val profile = activeProfile
        if (profile != null) {
            val curve = PeqMath.curve(profile.filters)
            val headroom = -(curve.maxOrNull()?.coerceAtLeast(0f) ?: 0f)
            val pre = if (profile.preamp != 0.0) minOf(profile.preamp.toFloat(), headroom) else headroom
            return Triple(PeqMath.CENTERS, curve, pre)
        }
        val g = gains
        return Triple(frequencies.map { it.toDouble() }, g, -(g.maxOrNull()?.coerceAtLeast(0f) ?: 0f))
    }

    fun changeEnabled(context: Context, on: Boolean) {
        enabled = on
        save(context)
    }

    fun changeBandCount(context: Context, count: Int) {
        bandCount = if (count == 15) 15 else 10
        if (preset != "Custom") { applyPreset(context, preset); return }
        // Carry your own curve over to the new band layout, unless it's still the one that was
        // carried over from there (switching back and forth doesn't blur it).
        if (bandCount == 15) { if (gains10 != carried(FIFTEEN, gains15, TEN)) gains15 = carried(TEN, gains10, FIFTEEN) }
        else if (gains15 != carried(TEN, gains10, FIFTEEN)) gains10 = carried(FIFTEEN, gains15, TEN)
        save(context)
    }

    fun changeGain(context: Context, index: Int, db: Float) {
        val clamped = db.coerceIn(-MAX_DB, MAX_DB)
        if (bandCount == 15) gains15 = gains15.toMutableList().also { it[index] = clamped }
        else gains10 = gains10.toMutableList().also { it[index] = clamped }
        preset = "Custom"
        save(context)
    }

    fun applyPreset(context: Context, name: String) {
        val points = PRESETS.firstOrNull { it.first == name }?.second ?: return
        gains10 = TEN.map { interpolate(points, it) }
        gains15 = FIFTEEN.map { interpolate(points, it) }
        preset = name
        save(context)
    }

    /** The curve drawn with [gains] on the bands [from], read off at the bands [to]. */
    private fun carried(from: List<Int>, gains: List<Float>, to: List<Int>): List<Float> {
        val points = from.zip(gains)
        return to.map { interpolate(points, it) }
    }

    /** Straight lines between preset points on a log-frequency scale; flat beyond the ends. */
    private fun interpolate(points: List<Pair<Int, Float>>, freq: Int): Float {
        val sorted = points.sortedBy { it.first }
        if (freq <= sorted.first().first) return sorted.first().second
        if (freq >= sorted.last().first) return sorted.last().second
        val i = sorted.indexOfLast { it.first <= freq }
        val (f0, g0) = sorted[i]
        val (f1, g1) = sorted[i + 1]
        val t = (ln(freq.toDouble()) - ln(f0.toDouble())) / (ln(f1.toDouble()) - ln(f0.toDouble()))
        return (g0 + (g1 - g0) * t).toFloat()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("eq", Context.MODE_PRIVATE)

    private fun readGains(json: String?, n: Int): List<Float> = try {
        val arr = JSONArray(json ?: "[]")
        List(n) { i -> if (i < arr.length()) arr.getDouble(i).toFloat() else 0f }
    } catch (e: Exception) {
        List(n) { 0f }
    }

    private fun save(context: Context) {
        deviceKey?.takeIf { perDevice }?.let { key ->
            deviceSetups.put(key, JSONObject()
                .put("name", deviceName)
                .put("enabled", enabled)
                .put("bands", bandCount)
                .put("gains10", JSONArray(gains10.map { it.toDouble() }).toString())
                .put("gains15", JSONArray(gains15.map { it.toDouble() }).toString())
                .put("preset", preset)
                .put("activeProfile", activeProfileId ?: ""))
        }
        prefs(context).edit {
            putBoolean("perDevice", perDevice)
            putString("devices", deviceSetups.toString())
            putBoolean("enabled", enabled)
            putInt("bands", bandCount)
            putString("gains10", JSONArray(gains10.map { it.toDouble() }).toString())
            putString("gains15", JSONArray(gains15.map { it.toDouble() }).toString())
            putString("preset", preset)
            putString("profiles", JSONArray(profiles.map { it.toJson() }).toString())
            putString("activeProfile", activeProfileId)
        }
        onChange?.invoke()
    }
}

/**
 * Runs the equalizer on the player's audio with Android's DynamicsProcessing effect (Android 9+):
 * one EQ band per slider, a pre-gain that makes room for boosts, and a limiter so nothing clips.
 */
class EqEngine {
    private var effect: DynamicsProcessing? = null
    private var sessionId = 0
    private var bands = 0

    fun attach(audioSessionId: Int) {
        if (audioSessionId == sessionId && effect != null) return
        sessionId = audioSessionId
        release()
        apply()
    }

    fun apply() {
        if (Build.VERSION.SDK_INT < 28 || sessionId == 0) return
        try {
            if (!EqSettings.enabled) {
                effect?.enabled = false
                return
            }
            val (freqs, gains, inputGain) = EqSettings.effectiveBands()
            if (effect == null || bands != freqs.size) rebuild(freqs.size)
            val fx = effect ?: return
            for (i in freqs.indices) {
                val cutoff = if (i < freqs.size - 1) sqrt(freqs[i] * freqs[i + 1]).toFloat() else 20_000f
                fx.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, cutoff, gains[i]))
            }
            fx.setInputGainAllChannelsTo(inputGain)
            fx.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
            fx.enabled = true
            EqSettings.problem = null
        } catch (e: Exception) {
            EqSettings.problem = "This phone couldn't start the equalizer."
            release()
        }
    }

    private fun rebuild(bandCount: Int) {
        release()
        if (Build.VERSION.SDK_INT < 28) return
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,          // channels
            true, bandCount, // pre-EQ: our bands
            false, 0,   // multiband compressor: off
            false, 0,   // post-EQ: off
            true,       // limiter
        ).build()
        effect = DynamicsProcessing(0, sessionId, config)
        bands = bandCount
    }

    fun release() {
        runCatching { effect?.release() }
        effect = null
        bands = 0
    }
}
