package com.linkedplayer.shared

import com.linkedplayer.shared.ScrobbleRules.Step
import org.junit.Assert.assertEquals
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
}
