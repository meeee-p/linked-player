package com.linkedplayer.shared

import com.linkedplayer.shared.ScrobbleRules.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrobbleRulesTest {
    @Test fun sessionEndedSignsOut() = assertEquals(Step.SIGN_OUT, ScrobbleRules.step(9, 50))

    @Test fun busyOrRefusedAppKeepsEverything() {
        for (code in listOf(8, 11, 16, 29, 4, 10, 13, 14, 15, 26)) {
            assertEquals(Step.WAIT, ScrobbleRules.step(code, 50))
            assertEquals(Step.WAIT, ScrobbleRules.step(code, 1))
        }
    }

    @Test fun badDataIsTriedOneByOneThenDropped() {
        assertEquals(Step.ONE_BY_ONE, ScrobbleRules.step(6, 50))
        assertEquals(Step.ONE_BY_ONE, ScrobbleRules.step(7, 2))
        assertEquals(Step.DROP, ScrobbleRules.step(6, 1))
        assertEquals(Step.DROP, ScrobbleRules.step(99, 1))
    }

    @Test fun messages() {
        assertEquals("Last.fm is busy. Scrobbles will be sent later.", ScrobbleRules.message(29))
        assertEquals("Last.fm turned the app away (error 26). Scrobbles are kept.", ScrobbleRules.message(26))
        assertEquals("daily scrobble limit reached", ScrobbleRules.ignoredReason(5))
    }

    @Test
    fun scrobbleRuleFollowsTheSettings() {
        // The defaults are the play rule.
        for ((played, len) in listOf(0L to 200_000L, 99_999L to 200_000L, 100_000L to 200_000L, 239_999L to 600_000L, 240_000L to 600_000L, 20_000L to 30_000L)) {
            assertEquals(countsAsPlay(played, len), countsAsScrobble(played, len, 50, 4, 30))
        }
        assertFalse(countsAsScrobble(179_000, 200_000, 90, 0, 30))
        assertTrue(countsAsScrobble(180_000, 200_000, 90, 0, 30))
        assertTrue(countsAsScrobble(120_000, 1_200_000, 50, 2, 30))
        assertFalse(countsAsScrobble(60_000, 60_000, 50, 4, 60))
        assertTrue(countsAsScrobble(30_500, 61_000, 50, 4, 60))
        assertEquals(
            "A song is scrobbled once you've played half of it or 4 minutes, whichever comes first. Songs of 30 s or less aren't scrobbled. Play counts in Stats keep the usual rule (half a song or 4 minutes).",
            ScrobbleChoices.describe(50, 4, 30),
        )
    }
}
