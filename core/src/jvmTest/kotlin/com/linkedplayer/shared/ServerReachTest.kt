package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerReachTest {
    private val reach = ServerReach()

    @Test fun oneMissIsAHiccup() {
        assertFalse(reach.checked(false))
        assertFalse(reach.unreachable)
        assertEquals(3_000L, reach.nextCheckMs) // looked at again right away
        assertFalse(reach.checked(true))
        assertFalse(reach.checked(false)) // counts from the start again
        assertFalse(reach.unreachable)
    }

    @Test fun twoMissesThenBackAtTheFirstAnswer() {
        reach.checked(false)
        assertTrue(reach.checked(false))
        assertTrue(reach.unreachable)
        assertFalse(reach.checked(false)) // still away: nothing new
        assertEquals(20_000L, reach.nextCheckMs)
        assertTrue(reach.checked(true))
        assertFalse(reach.unreachable)
        assertEquals(60_000L, reach.nextCheckMs)
    }

    @Test fun anotherServerStartsAfresh() {
        repeat(2) { reach.checked(false) }
        reach.reset()
        assertFalse(reach.unreachable)
        assertFalse(reach.checked(false))
    }
}
