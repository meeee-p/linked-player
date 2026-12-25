package com.linkedplayer.app.player

import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/**
 * Smooth volume. Android's music volume only has 15–30 steps, so the Now Playing bar sets the
 * nearest step above where you drag and trims the rest inside the player. The playback service
 * multiplies this trim into its own volume (leveling and sleep-timer fade).
 */
object FineVolume {
    /** 0–1, multiplied into the player's volume. */
    @Volatile var factor = 1f
        private set
    var onChange: (() -> Unit)? = null

    fun set(value: Float) {
        val v = value.coerceIn(0f, 1f)
        if (v == factor) return
        factor = v
        onChange?.invoke()
    }

    /** Roughly how much quieter each phone volume step is, in dB. */
    private fun stepDb(max: Int) = (60f / max).coerceIn(1.5f, 5f)

    /** Splits a 0–1 bar position into the phone's volume step and the in-app trim for it. */
    fun split(level: Float, max: Int): Pair<Int, Float> {
        val target = level.coerceIn(0f, 1f) * max
        val step = ceil(target - 1e-4f).toInt().coerceIn(0, max)
        if (step == 0) return 0 to 0f
        val within = target - (step - 1) // 0..1 inside this step
        val trim = if (step == 1) within else 10f.pow(-(1f - within) * stepDb(max) / 20f)
        return step to trim.coerceIn(0f, 1f)
    }

    /** The bar position for the phone's current [step] and the current trim. */
    fun level(step: Int, max: Int): Float {
        if (step <= 0 || factor >= 1f) return step.toFloat() / max
        val within = if (step == 1) factor else (1f + 20f * log10(factor.coerceAtLeast(1e-4f)) / stepDb(max)).coerceIn(0f, 1f)
        return ((step - 1) + within) / max
    }
}
