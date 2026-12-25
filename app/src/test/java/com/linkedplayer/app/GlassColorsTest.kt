package com.linkedplayer.app

import com.linkedplayer.app.ui.parts.GlassColors
import com.linkedplayer.app.ui.parts.GlassColors.BLACK
import com.linkedplayer.app.ui.parts.GlassColors.WHITE
import com.linkedplayer.app.ui.parts.GlassColors.contrast
import com.linkedplayer.app.ui.parts.GlassColors.legible
import com.linkedplayer.shared.CoverColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text on glass must stay readable (4.5:1) over the worst thing that can scroll behind it. */
class GlassColorsTest {
    /** Over a plain page, and over album pages in their covers' colors. */
    private val looks = listOf(GlassColors.Dark, GlassColors.Light) +
        listOf(WHITE, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0x00FFFF, 0xFF00FF).flatMap { c ->
            listOf(
                GlassColors.Dark.over(CoverColors.plainPage(c, dark = true, accent = c).behindBars),
                GlassColors.Light.over(CoverColors.plainPage(c, dark = false, accent = c).behindBars),
            )
        }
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
}
