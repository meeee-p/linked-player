package com.linkedplayer.shared

/**
 * Whether the music server can be reached, from how each check went: two misses in a row mean it can't
 * (one can be a hiccup), one answer means it can again. The phones turn on offline mode by themselves
 * while it can't. (Windows counts the same way in `offline.rs`, but checks less often.)
 */
class ServerReach {
    var unreachable = false
        private set
    private var misses = 0

    /** How long to wait before the next check: a miss is checked again right away. */
    val nextCheckMs: Long get() = if (unreachable) 20_000 else if (misses > 0) 3_000 else 60_000

    /** A check got an answer, or didn't. Returns whether [unreachable] changed. */
    fun checked(answered: Boolean): Boolean {
        misses = if (answered) 0 else misses + 1
        val now = if (unreachable) !answered else misses >= 2
        return (now != unreachable).also { unreachable = now }
    }

    /** Another server, or none. */
    fun reset() { unreachable = false; misses = 0 }
}
