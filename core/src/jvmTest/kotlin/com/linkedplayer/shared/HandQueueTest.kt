package com.linkedplayer.shared

import com.linkedplayer.shared.HandQueue.Landing
import com.linkedplayer.shared.HandQueue.Parts
import org.junit.Assert.assertEquals
import org.junit.Test

/** Lists as text: a capital is a song added by hand. The same cases as `hand_queue.rs`. */
class HandQueueTest {
    private fun ids(s: String) = s.lowercase().toList()
    private fun hand(s: String) = s.map { it.isUpperCase() }
    private fun place(s: String, playing: Char, group: String = "", next: Boolean) =
        HandQueue.place(ids(s), hand(s), s.indexOf(playing), group.toList(), next)
    /** The list after going from song [from] to song [to]. */
    private fun go(s: String, from: Char, to: Char, group: String = "") =
        HandQueue.moved(s.toList(), HandQueue.moves(ids(s), hand(s), s.indexOf(from), s.indexOf(to), group.toList())).joinToString("")

    @Test fun nextGoesFirstAndLastGoesLastInTheQueue() {
        assertEquals(1, place("abc", 'a', next = true))
        assertEquals(1, place("abc", 'a', next = false))
        assertEquals(1, place("aXYbc", 'a', next = true))
        assertEquals(3, place("aXYbc", 'a', next = false))
        assertEquals(1, place("a", 'a', next = false))
        assertEquals(0, HandQueue.place(emptyList<Char>(), emptyList(), 0, emptyList(), true))
        // Songs added by hand that played already don't count.
        assertEquals(3, place("aXbc", 'b', next = false))
    }

    @Test fun linkedSongsFinishFirst() {
        assertEquals(3, place("abcde", 'a', "abc", next = true))
        assertEquals(3, place("abcXde", 'a', "abc", next = true))
        assertEquals(4, place("abcXde", 'a', "abc", next = false))
        // A linked group in the Queue isn't cut in two either.
        assertEquals(4, place("aXYZWb", 'X', "xyz", next = true))
        assertEquals(5, place("aXYZWb", 'X', "xyz", next = false))
        // Only what follows in the group's order counts.
        assertEquals(2, place("acbd", 'c', "abc", next = true))
    }

    @Test fun jumpingAheadKeepsTheQueue() {
        assertEquals("abcdXYe", go("aXYbcde", 'a', 'd'))
        assertEquals("abcdXYe", go("aXYbcde", 'a', 'd', "abc")) // d isn't in that group
        assertEquals("abcdeXYf", go("aXYbcdef", 'a', 'd', "de"))
        assertEquals("abXYcd", go("abXYcd", 'a', 'b', "ab"))
        assertEquals("aXYbc", go("aXYbc", 'a', 'X'))
        assertEquals("aXYbc", go("aXYbc", 'a', 'Y')) // jumped within the Queue: X is skipped
        assertEquals("aXYbc", go("aXYbc", 'Y', 'b')) // it's over
    }

    @Test fun goingBackKeepsTheQueueNext() {
        assertEquals("aXYbc", go("abXYc", 'b', 'a'))
        assertEquals("aXYbc", go("aXYbc", 'X', 'a')) // the song you go back from is next again
        assertEquals("aXYbc", go("aXbYc", 'b', 'a'))
        assertEquals("abcXd", go("abcXd", 'b', 'a', "abc"))
        assertEquals("abc", go("abc", 'c', 'a'))
    }

    @Test fun theTwoParts() {
        assertEquals(Parts(0, 2), HandQueue.parts(hand("aXYb"), 0))
        assertEquals(Parts(1, 1), HandQueue.parts(hand("abXc"), 0))
        assertEquals(Parts(0, 0), HandQueue.parts(hand("Xab"), 1))
        assertEquals(Parts(0, 1), HandQueue.parts(hand("XY"), 0))
    }

    @Test fun droppingInEitherPart() {
        // Rows: Queue, X, Y, Continue Playing, a, b
        val p = Parts(0, 2)
        assertEquals(listOf(1, 2, 4, 5), (0..3).map { HandQueue.row(p, it) })
        assertEquals(Landing(0, true), HandQueue.landing(p, 2, 0)) // above "Queue": its first song
        assertEquals(Landing(0, true), HandQueue.landing(p, 2, 1))
        assertEquals(Landing(2, true), HandQueue.landing(p, 2, 3)) // just above "Continue Playing"
        assertEquals(Landing(2, false), HandQueue.landing(p, 2, 4)) // where it was
        assertEquals(Landing(1, false), HandQueue.landing(p, 1, 3)) // out of the Queue
        assertEquals(Landing(3, false), HandQueue.landing(p, 0, 5))
        // Rows: a, b, Queue, X, Continue Playing, c
        val led = Parts(2, 1)
        assertEquals(listOf(0, 1, 3, 5), (0..3).map { HandQueue.row(led, it) })
        assertEquals(Landing(0, false), HandQueue.landing(led, 3, 0))
        assertEquals(Landing(2, true), HandQueue.landing(led, 3, 3))
        assertEquals(Landing(1, true), HandQueue.landing(led, 0, 2))
        // No Queue: just places.
        assertEquals(Landing(4, false), HandQueue.landing(Parts(0, 0), 1, 4))
        for (parts in listOf(p, led)) for (i in 0..3) {
            assertEquals(Landing(i, i in parts.lead until parts.lead + parts.queued), HandQueue.landing(parts, i, HandQueue.row(parts, i)))
        }
    }
}
