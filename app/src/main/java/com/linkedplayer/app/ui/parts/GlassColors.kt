package com.linkedplayer.app.ui.parts

import com.linkedplayer.shared.CoverColors

/**
 * The numbers behind the glass (Glass.kt): how clear it is, and which text colors stay readable on
 * it. Plain math on 0xRRGGBB ints, so it's unit-tested (GlassColorsTest): text on glass keeps
 * 4.5:1 contrast even over the worst thing that can scroll behind it.
 */
internal object GlassColors {
    /** One theme's glass: its tint, the page behind it, and the highlight on the chosen tab. */
    class Look(val page: Int, val tint: Int, val alpha: Float, val pill: Int, val pillAlpha: Float, val text: Int, val secondary: Int) {
        val dark get() = text == WHITE
        /** The brightest (dark theme) or darkest (light theme) thing that can be behind the glass. */
        val worstContent get() = if (dark) WHITE else BLACK
        /** The same glass over a page in a cover's colors (CoverPage.behindBars). */
        fun over(page: Int) = Look(page, tint, alpha, pill, pillAlpha, text, secondary)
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

    // The math is shared with the iPhone (CoverColors in :core).
    fun over(top: Int, alpha: Float, bottom: Int): Int = CoverColors.over(top, alpha, bottom)
    fun contrast(a: Int, b: Int): Double = CoverColors.contrast(a, b)

    /** [color], moved just far enough towards white or black to be readable on [background]. */
    fun legible(color: Int, background: Int, target: Double = 4.5): Int = CoverColors.legible(color, background, target)

    /** What's directly behind text on the glass, over the worst content, where the page fades by [fade]. */
    fun behindText(look: Look, fade: Float, onPill: Boolean = false): Int {
        val glass = over(look.tint, look.alpha, over(look.page, fade, look.worstContent))
        return if (onPill) over(look.pill, look.pillAlpha, glass) else glass
    }
}
