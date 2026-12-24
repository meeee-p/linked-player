package com.linkedplayer.shared

/** Picking up a saved queue where it stopped, when some of its songs are gone since (every app). */
object SavedPlace {
    /** Where to start among the songs that are left. [same]: that's the saved song itself, so its
     *  saved position counts; else it's the next one left, from its beginning. */
    data class Spot(val index: Int, val same: Boolean)

    /** [kept]: for each saved song in order, whether it's still there. [index]: the song that was playing. */
    fun resumeAt(kept: List<Boolean>, index: Int): Spot {
        val before = kept.take(index).count { it }
        if (kept.getOrElse(index) { false }) return Spot(before, true)
        return Spot(before.coerceAtMost(kept.count { it } - 1).coerceAtLeast(0), false)
    }
}
