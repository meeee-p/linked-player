package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DebugTextTest {
    @Test fun secretsAreTakenOut() {
        val url = "https://music.tail1234.ts.net/rest/stream?u=me&t=abc123&s=salt&v=1.16.1&id=42"
        val out = DebugText.redact("Couldn't load $url from 192.168.1.20:4533 for me@example.com")
        assertFalse(out.contains("tail1234"))
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("salt"))
        assertFalse(out.contains("192.168"))
        assertFalse(out.contains("example.com"))
        assertEquals(true, out.contains("id=42"))
        assertEquals(true, out.contains("https://<server>/rest/stream"))
    }

    @Test fun linesAreOneLineAndTrimmed() {
        assertEquals("2026-12-02 10:00:00 E sync: a b", DebugText.line("2026-12-02 10:00:00", 'E', "sync", "a\nb"))
        val lines = listOf("2026-11-20 x", "2026-11-27 y", "2026-12-02 z")
        assertEquals(listOf("2026-11-27 y", "2026-12-02 z"), DebugText.trim(lines, "2026-11-25"))
    }
}
