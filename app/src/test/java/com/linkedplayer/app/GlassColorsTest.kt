package com.linkedplayer.app

import com.linkedplayer.app.GlassColors.BLACK
import com.linkedplayer.app.GlassColors.WHITE
import com.linkedplayer.app.GlassColors.contrast
import com.linkedplayer.app.GlassColors.legible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text on glass must stay readable (4.5:1) over the worst thing that can scroll behind it. */
class GlassColorsTest {
    private val looks = listOf(GlassColors.Dark, GlassColors.Light)
    /** Every accent in Settings → Appearance (AccentChoice). */
    private val accents = listOf(0xFA2D48, 0xFF375F, 0xFF9F0A, 0x30D158, 0x30B0C7, 0x0A84FF, 0x5E5CE6, 0xAF52DE)

    private fun readable(text: Int, background: Int) =
        assertTrue("%06x on %06x is %.2f".format(text, background, contrast(text, background)), contrast(text, background) >= 4.5)

    @Test fun contrastMatchesTheStandard() {
        assertEquals(21.0, contrast(BLACK, WHITE), 0.01)
        assertEquals(1.0, contrast(0x123456, 0x123456), 0.001)
        assertEquals(4.48, contrast(0x777777, WHITE), 0.01)
    }

    @Test fun miniPlayerTextIsReadableOverAnything() {
        for (look in looks) {
            val behind = GlassColors.behindText(look, GlassColors.FADE_PLAYER)
            readable(look.text, behind)
            readable(legible(look.secondary, behind), behind)
            // And over an empty page, the usual case.
            val empty = GlassColors.over(look.tint, look.alpha, look.page)
            readable(legible(look.secondary, behind), empty)
        }
    }

    @Test fun tabsAreReadableOverAnything() {
        for (look in looks) {
            readable(look.secondary, GlassColors.behindText(look, GlassColors.FADE_TABS))
            val pill = GlassColors.behindText(look, GlassColors.FADE_TABS, onPill = true)
            val emptyPill = GlassColors.over(look.pill, look.pillAlpha, GlassColors.over(look.tint, look.alpha, look.page))
            for (a in accents) {
                readable(legible(a, pill), pill)
                readable(legible(a, pill), emptyPill)
            }
        }
    }

    @Test fun solidButtonsTakeWhiteText() {
        for (a in accents) readable(WHITE, legible(a, WHITE))
    }

    @Test fun accentIsReadableOnCardsAndMessages() {
        // The cards' and pop-up messages' colors in both themes (AppTheme).
        for (background in listOf(0x1C1C1E, 0xF2F2F7, 0xE5E5EA, 0x2C2C2E)) for (a in accents) readable(legible(a, background), background)
    }

    @Test fun legibleLeavesReadableColorsAlone() {
        assertEquals(0xFF9F0A, legible(0xFF9F0A, BLACK))
        assertEquals(0x48484D, legible(0x48484D, WHITE))
    }

    @Test fun washSmoothsThePictureAndKeepsItsColors() {
        // Left half red, right half blue.
        val side = 48
        val out = GlassColors.wash(IntArray(side * side) { if (it % side < side / 2) 0xFF0000 else 0x0000FF }, side, side, 7)
        assertTrue((out[0] shr 16) > 200)
        assertTrue((out[side - 1] and 0xFF) > 200)
        // No hard edges left: neighbours differ by little.
        for (x in 1 until side) assertTrue(kotlin.math.abs((out[x] shr 16) - (out[x - 1] shr 16)) < 16)
        // One plain color stays that color.
        assertTrue(GlassColors.wash(IntArray(64) { 0x336699 }, 8, 8, 2).all { it == 0x336699 })
    }

    @Test fun washTonesKeepTextReadable() {
        for (c in accents + listOf(WHITE, BLACK, 0x808080)) {
            readable(WHITE, GlassColors.atMost(c, 0.09))
            readable(BLACK, GlassColors.atLeast(c, 0.5))
            // Now Playing's dimmed text is white at 60%.
            val np = GlassColors.atMost(c, 0.05)
            readable(GlassColors.over(WHITE, 0.6f, np), np)
        }
    }
}
