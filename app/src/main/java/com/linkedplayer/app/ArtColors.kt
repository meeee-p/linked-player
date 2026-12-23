package com.linkedplayer.app

import android.content.Context
import android.os.Build
import android.util.Size
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.linkedplayer.shared.CoverColors

/** Picks a group's bar color from its songs' album art. */
object ArtColors {

    /**
     * Returns a color taken from the album art of the first song in [songIds] that has colorful art,
     * gray when the art is only black and white, or null when there's no art.
     * Slow: call off the main thread.
     */
    fun colorFor(context: Context, songIds: List<Long>): Int? {
        var sawGray = false
        for (id in songIds) {
            val bitmap = ArtLoader.load(context, id, 200) ?: continue

            val palette = Palette.from(bitmap).maximumColorCount(16).generate()
            val swatch = palette.vibrantSwatch
                ?: palette.lightVibrantSwatch
                ?: palette.darkVibrantSwatch
                ?: palette.dominantSwatch
                ?: continue
            val tuned = tune(swatch.rgb)
            if (tuned != null) return tuned
            sawGray = true
        }
        // Black-and-white art (and no colorful art in the group): a gray that shows on both themes.
        return if (sawGray) GRAY else null
    }

    /** The gray used for groups whose album art has no color. */
    const val GRAY = 0xFF8E8E93.toInt()

    /**
     * Colors suggested from the group's album covers for the color picker: every distinct
     * swatch of the art, made bright enough to show as a bar (gray for black-and-white art).
     * Slow: call off the main thread.
     */
    fun suggestionsFor(context: Context, songIds: List<Long>): List<Int> {
        val out = LinkedHashSet<Int>()
        for (id in songIds.distinct().take(6)) {
            val bitmap = ArtLoader.load(context, id, 200) ?: continue
            val palette = Palette.from(bitmap).maximumColorCount(16).generate()
            listOfNotNull(
                palette.vibrantSwatch, palette.lightVibrantSwatch, palette.darkVibrantSwatch,
                palette.mutedSwatch, palette.lightMutedSwatch, palette.darkMutedSwatch, palette.dominantSwatch,
            ).forEach { out += tune(it.rgb) ?: GRAY }
        }
        // Drop near-duplicates so the row shows different colors.
        val distinct = ArrayList<Int>()
        for (c in out) if (distinct.none { close(it, c) }) distinct += c
        return distinct.take(10)
    }

    private fun close(a: Int, b: Int): Boolean {
        val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
        val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db < 30 * 30
    }

    /**
     * Keeps the art's hue but makes it vivid and mid-bright enough to show up as a thin bar
     * on both the white and the black background. Gray-ish art returns null.
     */
    private fun tune(rgb: Int): Int? {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(rgb, hsl)
        if (hsl[1] < 0.12f) return null
        hsl[1] = hsl[1].coerceAtLeast(0.5f)
        hsl[2] = hsl[2].coerceIn(0.45f, 0.62f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** A dark color from a song's album art, for the Now Playing background. Null if there's no art. */
    fun backgroundFor(context: Context, songId: Long): Int? {
        val bitmap = ArtLoader.load(context, songId, 200) ?: return null
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val rgb = (palette.darkVibrantSwatch ?: palette.darkMutedSwatch ?: palette.dominantSwatch ?: palette.vibrantSwatch)
            ?.rgb ?: return null
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(rgb, hsl)
        // Dark enough that white text is always readable.
        hsl[1] = hsl[1].coerceAtMost(0.6f)
        hsl[2] = hsl[2].coerceIn(0.12f, 0.26f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** A cover shrunk to the size [CoverColors] works with, as plain 0xRRGGBB pixels. */
    fun small(cover: android.graphics.Bitmap): IntArray {
        val side = CoverColors.SIDE
        // Covers can sit in graphics memory, where their pixels can't be read: copy those first.
        val plain = if (cover.config == android.graphics.Bitmap.Config.ARGB_8888) cover else cover.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(side * side)
        android.graphics.Bitmap.createScaledBitmap(plain, side, side, true).getPixels(pixels, 0, side, 0, 0, side, side)
        for (i in pixels.indices) pixels[i] = pixels[i] and 0xFFFFFF
        return pixels
    }

    /** [CoverColors]' background as a picture, to be stretched over the page. */
    fun picture(pixels: IntArray): android.graphics.Bitmap {
        val side = CoverColors.SIDE
        return android.graphics.Bitmap.createBitmap(
            IntArray(pixels.size) { 0xFF000000.toInt() or pixels[it] }, side, side, android.graphics.Bitmap.Config.ARGB_8888
        )
    }

    /** Now Playing's background from a song's cover, or null if there's none. Slow: call off the main thread. */
    fun nowPlaying(context: Context, songId: Long): android.graphics.Bitmap? =
        ArtLoader.load(context, songId, 200)?.let { picture(CoverColors.nowPlaying(small(it))) }
}
