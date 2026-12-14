package com.linkedplayer.shared

/**
 * What every app does when Last.fm turns scrobbles down, so Android, the iPhone and Windows
 * behave the same (the Rust preview has a port in `core/scrobble_rules.rs`).
 *
 * - The session ended (9): sign out, keep the queue for the next sign-in.
 * - Last.fm is busy (8, 11, 16, 29) or refused the app itself (4, 10, 13, 14, 15, 26): keep
 *   everything and try again later. Nothing is lost for a problem on Last.fm's side or the app's.
 * - Anything else is about the scrobbles themselves: a batch is sent again one by one, and only
 *   a single scrobble that is still turned down is dropped (and logged), so one bad song can't
 *   hold up the queue or take 49 good ones with it.
 */
object ScrobbleRules {
    /** Scrobbles sent in one request (Last.fm's limit). */
    const val BATCH = 50

    enum class Step { WAIT, SIGN_OUT, ONE_BY_ONE, DROP }

    private val busy = setOf(8, 11, 16, 29)
    private val appRefused = setOf(4, 10, 13, 14, 15, 26)

    /** What to do when a batch of [batchSize] scrobbles gets Last.fm error [code]. */
    fun step(code: Int, batchSize: Int): Step = when {
        code == 9 -> Step.SIGN_OUT
        code in busy || code in appRefused -> Step.WAIT
        batchSize > 1 -> Step.ONE_BY_ONE
        else -> Step.DROP
    }

    /** Words for the Last.fm card after error [code]. */
    fun message(code: Int): String = when {
        code == 9 -> "Last.fm signed you out. Sign in again to send your scrobbles."
        code in busy -> "Last.fm is busy. Scrobbles will be sent later."
        code in appRefused -> "Last.fm turned the app away (error $code). Scrobbles are kept."
        else -> "Last.fm turned down a scrobble (error $code)."
    }

    /** Why Last.fm ignored a scrobble it otherwise accepted (`ignoredMessage.code`), for the debug log. */
    fun ignoredReason(code: Int): String = when (code) {
        1 -> "artist ignored"
        2 -> "track ignored"
        3 -> "time too old"
        4 -> "time in the future"
        5 -> "daily scrobble limit reached"
        else -> "ignored (code $code)"
    }
}
