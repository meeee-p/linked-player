package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFormatTest {
    @Test fun m4aIsAlacWithBitDepthOrHighBitRate() {
        assertEquals("ALAC", AudioFormat.codec("m4a", 16, 900))
        assertEquals("ALAC", AudioFormat.codec("M4A", 0, 850))
        assertEquals("AAC", AudioFormat.codec("m4a", 0, 256))
        assertTrue(AudioFormat.isLossless("m4a", 24, 0))
        assertFalse(AudioFormat.isLossless("m4a", 0, 320))
    }

    @Test fun otherTypes() {
        assertEquals("FLAC", AudioFormat.codec("flac", 16, 900))
        assertEquals("MP3", AudioFormat.codec("mp3", 0, 320))
        assertEquals("Vorbis", AudioFormat.codec("ogg", 0, 192))
        assertEquals("Audio", AudioFormat.codec("", 0, 0))
        assertTrue(AudioFormat.isLossless("flac", 0, 0))
        assertFalse(AudioFormat.isLossless("mp3", 0, 320))
    }
}
