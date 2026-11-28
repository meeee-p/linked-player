package com.linkedplayer.app

import android.content.Context
import android.os.Build
import android.util.Size
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette

/** Picks a group's bar color from its songs' album art. */
object ArtColors {

    /**
     * Returns a color taken from the album art of the first song in [songIds] that has colorful art,
     * or null if none do (no art, black-and-white art, or Android older than 10).
     * Slow: call off the main thread.
     */
    fun colorFor(context: Context, songIds: List<Long>): Int? {
        for (id in songIds) {
            val bitmap = ArtLoader.load(context, id, 200) ?: continue

            val palette = Palette.from(bitmap).maximumColorCount(16).generate()
            val swatch = palette.vibrantSwatch
                ?: palette.lightVibrantSwatch
                ?: palette.darkVibrantSwatch
                ?: palette.dominantSwatch
                ?: continue
            return tune(swatch.rgb) ?: continue
        }
        return null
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
}
