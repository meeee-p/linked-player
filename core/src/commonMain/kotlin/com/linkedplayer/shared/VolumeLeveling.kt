package com.linkedplayer.shared

import kotlin.math.pow

/**
 * Volume leveling from ReplayGain numbers, the same on every app.
 *
 * The numbers come from the song's file tags or, for server songs, from the server: Navidrome
 * reads the tags when it scans and reports them with each song (OpenSubsonic `replayGain`), so
 * they still apply when the server converts the song to MP3 and the tags don't come along.
 * Navidrome doesn't measure loudness itself: the tags must be in the files (`rsgain`).
 */
object VolumeLeveling {
    /** Off, by song or by album: the saved setting's values on every app. */
    const val OFF = "Off"
    const val TRACK = "Track"
    const val ALBUM = "Album"

    /** The quietest the leveling ever makes a song, so a wrong tag can't silence it. */
    const val MIN_VOLUME = 0.05

    /**
     * The gain in dB for [mode]: by album prefers the album's number, by song the song's, each
     * falling back to the other. Null when leveling is off or there is no number.
     */
    fun pick(mode: String, trackGain: Double?, albumGain: Double?): Double? = when (mode) {
        ALBUM -> albumGain ?: trackGain
        TRACK -> trackGain ?: albumGain
        else -> null
    }

    /**
     * The player volume (0–1) for a gain. The phones' players can only turn a song down, so a
     * quiet song (positive gain) plays at full volume; no number means full volume too.
     */
    fun volume(gainDb: Double?): Double {
        if (gainDb == null || gainDb.isNaN()) return 1.0
        return 10.0.pow(gainDb / 20.0).coerceIn(MIN_VOLUME, 1.0)
    }

    /** A gain written as text in a tag ("-6.52 dB", "+1.3 dB", "-7"), or null. */
    fun parseGain(text: String): Double? =
        Regex("[-+]?\\d+(\\.\\d+)?").find(text)?.value?.toDoubleOrNull()

    /** [volume] of [pick], for callers that only want the answer. */
    fun volumeFor(mode: String, trackGain: Double?, albumGain: Double?): Double =
        volume(pick(mode, trackGain, albumGain))
}
