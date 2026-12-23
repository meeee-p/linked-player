package com.linkedplayer.app

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The numbers behind the glass (Glass.kt): how clear it is, and which text colors stay readable on
 * it. Plain math on 0xRRGGBB ints, so it's unit-tested (GlassColorsTest): text on glass keeps
 * 4.5:1 contrast even over the worst thing that can scroll behind it.
 */
internal object GlassColors {
    /** One theme's glass: its tint, the page behind it, and the highlight on the chosen tab. */
    class Look(val page: Int, val tint: Int, val alpha: Float, val pill: Int, val pillAlpha: Float, val text: Int, val secondary: Int) {
        /** The brightest (dark theme) or darkest (light theme) thing that can be behind the glass. */
        val worstContent get() = if (page == BLACK) WHITE else BLACK
    }

    const val BLACK = 0x000000
    const val WHITE = 0xFFFFFF

    /** Lower alpha = clearer glass. The owner asked for clearer than the first mockup (0.62 / 0.74). */
    val Dark = Look(BLACK, tint = 0x1C1C20, alpha = 0.42f, pill = 0x2C2C30, pillAlpha = 0.75f, text = WHITE, secondary = 0xD0D0D6)
    val Light = Look(WHITE, tint = 0xFAFAFC, alpha = 0.55f, pill = 0xE4E4E8, pillAlpha = 0.75f, text = BLACK, secondary = 0x48484D)

    /** Without blur, sharp text behind would show through: the glass is nearly solid instead. */
    const val SOLID_ALPHA = 0.94f

    /** How much the page fades out behind the bars: behind the mini player, and behind the tabs. */
    const val FADE_PLAYER = 0.5f
    const val FADE_TABS = 0.7f

    /** [top] at [alpha] drawn over [bottom]. */
    fun over(top: Int, alpha: Float, bottom: Int): Int {
        fun mix(shift: Int): Int {
            val a = (top shr shift) and 0xFF
            val b = (bottom shr shift) and 0xFF
            return (a * alpha + b * (1 - alpha)).roundToInt().coerceIn(0, 255) shl shift
        }
        return mix(16) or mix(8) or mix(0)
    }

    /** WCAG relative luminance, 0 (black) to 1 (white). */
    fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((rgb shr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /**
     * [color], moved just far enough towards white or black (whichever stands out more on
     * [background]) to be readable there. A color that's already readable comes back unchanged.
     */
    fun legible(color: Int, background: Int, target: Double = 4.5): Int {
        val towards = if (contrast(WHITE, background) >= contrast(BLACK, background)) WHITE else BLACK
        for (step in 0..50) {
            val c = over(towards, step / 50f, color)
            if (contrast(c, background) >= target) return c
        }
        return towards
    }

    /** What's directly behind text on the glass, over the worst content, where the page fades by [fade]. */
    fun behindText(look: Look, fade: Float, onPill: Boolean = false): Int {
        val glass = over(look.tint, look.alpha, over(look.page, fade, look.worstContent))
        return if (onPill) over(look.pill, look.pillAlpha, glass) else glass
    }

    /**
     * A small picture ([w] × [h] pixels) blurred until only its colors are left, for the wash behind
     * an album page and Now Playing. Three box blurs make a smooth one, so it can be stretched over
     * the whole screen without showing squares.
     */
    fun wash(pixels: IntArray, w: Int, h: Int, radius: Int): IntArray {
        var p = pixels
        repeat(3) { p = boxBlur(boxBlur(p, w, h, radius, across = true), w, h, radius, across = false) }
        return p
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int, across: Boolean): IntArray {
        val out = IntArray(src.size)
        val length = if (across) w else h
        val n = 2 * radius + 1
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (d in -radius..radius) {
                val at = ((if (across) x else y) + d).coerceIn(0, length - 1)
                val c = if (across) src[y * w + at] else src[at * w + x]
                r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
            }
            out[y * w + x] = ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
        return out
    }

    /** Darkens [rgb] until its luminance is at most [max] (so white text is readable on it). */
    fun atMost(rgb: Int, max: Double): Int = towardsUntil(rgb, BLACK) { luminance(it) <= max }

    /** Lightens [rgb] until its luminance is at least [min] (so black text is readable on it). */
    fun atLeast(rgb: Int, min: Double): Int = towardsUntil(rgb, WHITE) { luminance(it) >= min }

    private inline fun towardsUntil(rgb: Int, end: Int, ok: (Int) -> Boolean): Int {
        for (step in 0..50) over(end, step / 50f, rgb).let { if (ok(it)) return it }
        return end
    }
}
