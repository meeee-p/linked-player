package com.linkedplayer.shared

/**
 * What a server song's file is, from the details the server reports (file type, bit depth, bit
 * rate). Most types say it in the name; `.m4a` doesn't: it holds either Apple Lossless (ALAC) or
 * AAC. Navidrome reports a bit depth only for lossless files, and ALAC runs far above the 320 kbps
 * AAC tops out at, so either one tells them apart.
 */
object AudioFormat {
    private val losslessTypes = setOf("flac", "alac", "wav", "aif", "aiff", "wv", "ape", "dsf", "dff")
    private val mp4Types = setOf("m4a", "mp4", "m4b")

    /** Short name for the badge: "FLAC", "ALAC", "AAC", "MP3", … */
    fun codec(suffix: String, bitDepth: Int, bitRate: Int): String {
        val s = suffix.lowercase()
        return when {
            s in mp4Types -> if (isAlac(bitDepth, bitRate)) "ALAC" else "AAC"
            s == "aac" -> "AAC"
            s == "mp3" -> "MP3"
            s == "opus" -> "Opus"
            s == "ogg" || s == "oga" -> "Vorbis"
            s == "wv" -> "WavPack"
            s == "aif" || s == "aiff" -> "AIFF"
            s.isEmpty() -> "Audio"
            else -> s.uppercase()
        }
    }

    fun isLossless(suffix: String, bitDepth: Int, bitRate: Int): Boolean {
        val s = suffix.lowercase()
        return s in losslessTypes || (s in mp4Types && isAlac(bitDepth, bitRate))
    }

    private fun isAlac(bitDepth: Int, bitRate: Int) = bitDepth > 0 || bitRate > 400

    /** One line for the quality details: what the format is, in plain words. */
    fun describe(codec: String): String = when (codec) {
        "ALAC" -> "Apple Lossless (ALAC): the same sound as the CD or studio file, in an .m4a file"
        "AAC" -> "AAC: compressed, like Apple Music's own songs; smaller, very close to lossless"
        "FLAC" -> "FLAC: lossless, the same sound as the CD or studio file"
        "MP3" -> "MP3: compressed; smaller, close to lossless at 320 kbps"
        "Opus", "Vorbis" -> "$codec: compressed"
        "WAV", "AIFF", "PCM" -> "$codec: uncompressed, lossless"
        else -> codec
    }
}
