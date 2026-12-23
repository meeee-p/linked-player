package com.linkedplayer.shared

import com.linkedplayer.shared.CoverColors.BLACK
import com.linkedplayer.shared.CoverColors.SIDE
import com.linkedplayer.shared.CoverColors.WHITE
import com.linkedplayer.shared.CoverColors.contrast
import com.linkedplayer.shared.CoverColors.luminance
import com.linkedplayer.shared.CoverColors.over
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text on an album page in its cover's colors is readable on every spot of it, whatever the cover. */
class CoverColorsTest {
    /** The accents of both apps. */
    private val accents = listOf(
        0xFA2D48, 0xFF375F, 0xFF9F0A, 0x30D158, 0x30B0C7, 0x0A84FF, 0x5E5CE6, 0xAF52DE,
        0xFF3B30, 0xFF2D55, 0xFF9500, 0x34C759, 0x007AFF, 0x5856D6,
    )

    private fun picture(at: (Int, Int) -> Int) = IntArray(SIDE * SIDE) { at(it % SIDE, it / SIDE) }

    private val covers: Map<String, IntArray> = buildMap {
        for (c in accents + listOf(WHITE, BLACK, 0x808080, 0xFFFF00, 0x00FFFF, 0x00FF00, 0x0000FF, 0x02006C)) put("plain %06x".format(c), picture { _, _ -> c })
        put("black and white halves", picture { x, _ -> if (x < SIDE / 2) BLACK else WHITE })
        put("yellow over blue", picture { _, y -> if (y < SIDE / 2) 0xFFFF00 else 0x0000FF })
        put("white with a red mark", picture { x, y -> if (x in 20..26 && y in 20..26) 0xFF0000 else WHITE })
        put("dark with a white mark", picture { x, y -> if (x in 10..30 && y in 10..30) WHITE else 0x101018 })
        val random = kotlin.random.Random(7)
        put("noise", picture { _, _ -> random.nextInt(0x1000000) })
        put("blocks of color", IntArray(64) { random.nextInt(0x1000000) }.let { b -> picture { x, y -> b[y / 6 * 8 + x / 6] } })
    }

    private fun check(what: String, color: Int, on: Int, atLeast: Double) {
        val c = contrast(color, on)
        assertTrue("$what: %06x on %06x is %.2f".format(color, on, c), c >= atLeast)
    }

    @Test fun allTextIsReadableOnEverySpot() {
        for ((name, cover) in covers) for (dark in listOf(true, false)) for (accent in accents) {
            val p = CoverColors.page(cover, dark, accent)
            val spots = HashSet<Int>()
            for (y in 0 until SIDE) for (x in 0 until SIDE) {
                spots += p.pixels[y * SIDE + x]
                // Stretching the picture also makes the colors in between.
                if (x > 0) spots += over(p.pixels[y * SIDE + x], 0.5f, p.pixels[y * SIDE + x - 1])
                if (y > 0) spots += over(p.pixels[y * SIDE + x], 0.5f, p.pixels[(y - 1) * SIDE + x])
            }
            for (spot in spots + listOf(p.page, p.field)) {
                check("$name, title", p.text, spot, 4.5)
                check("$name, artist", p.secondary, spot, 4.5)
                check("$name, accent", p.accent, spot, 4.5)
            }
            check("$name, Play", p.onButton, p.button, 4.5)
            // The Shuffle button is a clear tint over the page.
            check("$name, Shuffle", p.text, if (dark) over(WHITE, 0.12f, p.worst) else over(BLACK, 0.06f, p.worst), 4.5)
        }
    }

    @Test fun linkedBarsStandOutFromTheirOwnCover() {
        for ((name, cover) in covers) for (dark in listOf(true, false)) {
            val p = CoverColors.page(cover, dark, accents[0])
            for (color in accents + p.page) for (spot in p.pixels.toSet()) check("$name, bar", p.bar(color), spot, 2.9)
        }
    }

    @Test fun anOpaqueColorWorksAsABar() {
        val p = CoverColors.page(covers.getValue("plain 000000"), true, accents[0])
        assertEquals(0x30B0C7, p.bar(0xFF30B0C7.toInt()))
    }

    @Test fun nowPlayingCarriesDimmedText() {
        for ((name, cover) in covers) for (spot in CoverColors.nowPlaying(cover).toSet()) check(name, over(WHITE, 0.6f, spot), spot, 4.5)
    }

    @Test fun aDarkCoverKeepsItsColorAndABrightOneItsHue() {
        // "One Wayne G": already dark, so it stays as it is.
        val blue = CoverColors.page(covers.getValue("plain 02006c"), true, accents[0])
        assertTrue("%06x".format(blue.page), (blue.page and 0xFF) >= 0x6C && (blue.page shr 16) < 0x10)
        // Yellow gets darker but stays yellow.
        val yellow = CoverColors.page(covers.getValue("plain ffff00"), true, accents[0]).page
        assertTrue("%06x".format(yellow), (yellow shr 16) == ((yellow shr 8) and 0xFF) && (yellow and 0xFF) == 0 && (yellow shr 16) > 60)
    }

    @Test fun noVisibleStepsBetweenNeighbours() {
        for ((name, cover) in covers) for (dark in listOf(true, false)) {
            if (name == "noise") continue
            val p = CoverColors.page(cover, dark, accents[0]).pixels
            for (y in 0 until SIDE) for (x in 1 until SIDE) for (shift in listOf(16, 8, 0)) {
                val step = kotlin.math.abs(((p[y * SIDE + x] shr shift) and 0xFF) - ((p[y * SIDE + x - 1] shr shift) and 0xFF))
                assertTrue("$name (dark=$dark): a step of $step", step <= 20)
            }
        }
    }

    @Test fun barsFadeToAColorTheirTextIsReadableOn() {
        for (cover in covers.values) {
            assertTrue(luminance(CoverColors.page(cover, true, accents[0]).behindBars) <= 0.0201)
            assertTrue(luminance(CoverColors.page(cover, false, accents[0]).behindBars) >= 0.799)
        }
    }
}
