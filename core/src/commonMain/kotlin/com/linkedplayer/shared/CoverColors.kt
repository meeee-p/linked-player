package com.linkedplayer.shared

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * An album or playlist page in its cover's colors: the background, and the colors of everything on
 * it, all as 0xRRGGBB. Every text color here is readable (4.5:1) on the hardest spot of the
 * background, so on all of it ([CoverColors.page], tested in CoverColorsTest).
 */
class CoverPage(
    /** The background: a [CoverColors.SIDE] × [CoverColors.SIDE] picture, to be stretched over the page. */
    val pixels: IntArray,
    /** The background as one color, where a plain one is needed (behind a row being dragged). */
    val page: Int,
    /** The spot where text is hardest to read: the brightest one (dark theme) or the darkest (light). */
    val worst: Int,
    /** Titles. */
    val text: Int,
    /** Artists, track numbers, lengths: softer, with a little of the cover's color in it. */
    val secondary: Int,
    /** The accent color (the playing song, stars), moved lighter or darker until it can be read. */
    val accent: Int,
    /** The lines between rows. */
    val line: Int,
    /** The search box. */
    val field: Int,
    /** The Play button, and the text on it. */
    val button: Int,
    val onButton: Int,
    /** What the page fades to behind the floating bars (Android). */
    val behindBars: Int,
) {
    /** A linked group's bar, moved lighter or darker until it stands out here (its color often comes from this same cover). */
    fun bar(color: Int): Int = CoverColors.legible(color and 0xFFFFFF, worst, CoverColors.BAR_CONTRAST)
}

/**
 * Turns a cover into a page's colors, the same on Android and the iPhone. Plain math on 0xRRGGBB
 * ints: the cover is blurred until only its colors are left, then each spot is darkened (dark
 * theme) or lightened (light theme) just as far as text needs.
 */
object CoverColors {
    const val BLACK = 0x000000
    const val WHITE = 0xFFFFFF

    /** The size covers are shrunk to first, and of the background they become. */
    const val SIDE = 48

    /** How bright a dark page may get, how dark a light one, and how bright Now Playing's background (its text is dimmer). */
    const val DARK_MAX = 0.07
    const val LIGHT_MIN = 0.52
    const val NOW_PLAYING_MAX = 0.038

    /** 4.5:1 is the rule for text; a little more leaves room for rounding when the picture is stretched. */
    private const val TEXT_CONTRAST = 4.7
    const val BAR_CONTRAST = 3.0

    /** Blurring evens colors out, so they get this much stronger again. */
    private const val STRONGER = 1.35f

    /** The colors for a page whose cover, shrunk to [SIDE] × [SIDE], is [cover]. */
    fun page(cover: IntArray, dark: Boolean, accent: Int): CoverPage {
        val soft = wash(cover, SIDE, SIDE, radius = 7)
        for (i in soft.indices) soft[i] = stronger(soft[i], STRONGER)
        val average = average(soft)
        for (i in soft.indices) soft[i] = if (dark) atMost(soft[i], DARK_MAX) else atLeast(soft[i], LIGHT_MIN)
        var worst = soft[0]
        for (c in soft) if (if (dark) luminance(c) > luminance(worst) else luminance(c) < luminance(worst)) worst = c
        val mixed = average(soft)
        val page = if (dark) atMost(mixed, luminance(worst)) else atLeast(mixed, luminance(worst))
        val text = if (dark) WHITE else BLACK
        val deep = atMost(average, 0.05)
        return CoverPage(
            pixels = soft, page = page, worst = worst, text = text,
            secondary = legible(over(text, 0.62f, page), worst, TEXT_CONTRAST),
            accent = legible(accent and 0xFFFFFF, worst, TEXT_CONTRAST),
            line = over(text, 0.18f, page),
            field = if (dark) over(BLACK, 0.3f, page) else over(WHITE, 0.5f, page),
            button = if (dark) WHITE else deep,
            onButton = if (dark) deep else WHITE,
            behindBars = if (dark) atMost(page, 0.02) else atLeast(page, 0.8),
        )
    }

    /** A page in one color, for a cover that isn't a picture (Favorite Songs' star). */
    fun plainPage(color: Int, dark: Boolean, accent: Int): CoverPage = page(IntArray(SIDE * SIDE) { color and 0xFFFFFF }, dark, accent)

    /** Now Playing's background: always dark, and dark enough for its dimmed text (white at 60%). */
    fun nowPlaying(cover: IntArray): IntArray {
        val soft = wash(cover, SIDE, SIDE, radius = 7)
        for (i in soft.indices) soft[i] = atMost(stronger(soft[i], STRONGER), NOW_PLAYING_MAX)
        return soft
    }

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
    fun legible(color: Int, background: Int, target: Double): Int {
        val towards = if (contrast(WHITE, background) >= contrast(BLACK, background)) WHITE else BLACK
        for (step in 0..50) {
            val c = over(towards, step / 50f, color)
            if (contrast(c, background) >= target) return c
        }
        return towards
    }

    /**
     * A small picture ([w] × [h] pixels) blurred until only its colors are left. Three box blurs make
     * a smooth one, so it can be stretched over the whole screen without showing squares.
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

    private fun average(pixels: IntArray): Int {
        var r = 0L; var g = 0L; var b = 0L
        for (c in pixels) { r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF }
        val n = pixels.size
        return ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    /** [rgb] with its color [by] times as strong; a gray stays that gray. */
    private fun stronger(rgb: Int, by: Float): Int {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val gray = 0.299f * r + 0.587f * g + 0.114f * b
        fun move(c: Int) = (gray + (c - gray) * by).roundToInt().coerceIn(0, 255)
        return (move(r) shl 16) or (move(g) shl 8) or move(b)
    }

    /** Darkens [rgb] until its luminance is at most [max] (so white text is readable on it). */
    fun atMost(rgb: Int, max: Double): Int = towardsUntil(rgb, BLACK) { luminance(it) <= max }

    /** Lightens [rgb] until its luminance is at least [min] (so black text is readable on it). */
    fun atLeast(rgb: Int, min: Double): Int = towardsUntil(rgb, WHITE) { luminance(it) >= min }

    /** The smallest move towards [end] that is [ok]: found by halving, so neighbouring spots don't jump in steps. */
    private inline fun towardsUntil(rgb: Int, end: Int, ok: (Int) -> Boolean): Int {
        if (ok(rgb)) return rgb
        var no = 0f
        var yes = 1f
        repeat(12) {
            val half = (no + yes) / 2
            if (ok(over(end, half, rgb))) yes = half else no = half
        }
        return over(end, yes, rgb)
    }
}
