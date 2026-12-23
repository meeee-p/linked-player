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

    /**
     * A song's cover blurred down to its colors (48 × 48, to be stretched), toned so text is readable
     * on it: dark enough for white text in the dark theme and on Now Playing (darker still, for its
     * dimmed text), light enough for black text in the light theme. Null if there's no cover.
     * Slow: call off the main thread.
     */
    fun wash(context: Context, songId: Long, dark: Boolean, forNowPlaying: Boolean): android.graphics.Bitmap? {
        val cover = ArtLoader.load(context, songId, 200) ?: return null
        val side = 48
        val small = android.graphics.Bitmap.createScaledBitmap(cover, side, side, true)
            .let { if (it.config == android.graphics.Bitmap.Config.ARGB_8888) it else it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) }
        val pixels = IntArray(side * side)
        small.getPixels(pixels, 0, side, 0, 0, side, side)
        val out = GlassColors.wash(pixels, side, side, radius = 7)
        for (i in out.indices) {
            val c = when {
                forNowPlaying -> GlassColors.atMost(out[i], 0.05)
                dark -> GlassColors.atMost(out[i], 0.09)
                else -> GlassColors.atLeast(out[i], 0.5)
            }
            out[i] = 0xFF000000.toInt() or c
        }
        return android.graphics.Bitmap.createBitmap(out, side, side, android.graphics.Bitmap.Config.ARGB_8888)
    }
}
