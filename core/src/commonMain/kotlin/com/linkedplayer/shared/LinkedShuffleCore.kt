package com.linkedplayer.shared

import kotlin.random.Random

/** Sort key that ignores case and a leading "The ", so "The Beatles" sorts under B. */
fun nameKey(s: String): String {
    val t = s.trim().lowercase()
    return if (t.startsWith("the ") && t.length > 4) t.substring(4) else t
}

/** "1 song" or "12 songs". */
fun songCount(n: Int): String = if (n == 1) "1 song" else "$n songs"

/** "1 play" or "12 plays". */
fun playCount(n: Int): String = if (n == 1) "1 play" else "$n plays"

/**
 * The app's signature shuffle, for any kind of song (the phone's and the watch's): each linked
 * group plays back to back in its saved order, as one block.
 *
 * - [groups]: song ids per group, earlier groups win when a song is in two (put a playlist's own
 *   links before library-wide ones). Ids not in [items] are skipped; the rest still stay together.
 * - Every item appears exactly once.
 * - [smart]: each artist's blocks are spaced evenly through the list (random start, a little
 *   jitter), so the same artist rarely plays twice in a row. A block counts as its first song's artist.
 */
fun <T> linkedShuffle(
    items: List<T>,
    groups: List<List<Long>>,
    id: (T) -> Long,
    artist: (T) -> String,
    smart: Boolean,
    random: Random = Random.Default,
): List<T> {
    val byId = items.associateBy(id)
    val used = HashSet<Long>()
    val blocks = ArrayList<List<T>>()
    for (group in groups) {
        val members = group.mapNotNull { gid -> if (gid in used) null else byId[gid] }
        if (members.isNotEmpty()) {
            members.forEach { used.add(id(it)) }
            blocks.add(members)
        }
    }
    for (item in items) if (used.add(id(item))) blocks.add(listOf(item))

    if (!smart) {
        blocks.shuffle(random)
        return blocks.flatten()
    }
    val byArtist = blocks.groupBy { nameKey(artist(it.first())) }
    val placed = ArrayList<Pair<Double, List<T>>>(blocks.size)
    for ((_, artistBlocks) in byArtist) {
        val shuffled = artistBlocks.shuffled(random)
        val k = shuffled.size
        val offset = random.nextDouble() / k
        shuffled.forEachIndexed { i, block ->
            val jitter = (random.nextDouble() - 0.5) * 0.2 / k
            placed.add((i.toDouble() / k + offset + jitter) to block)
        }
    }
    return placed.sortedBy { it.first }.flatMap { it.second }
}

/**
 * Whether a song has played long enough to count as a play (and a Last.fm scrobble): longer than
 * 30 seconds, and played for half its length or 4 minutes, whichever comes first.
 * [lengthMs] ≤ 0 means the length is unknown, which never counts.
 */
fun countsAsPlay(playedMs: Long, lengthMs: Long): Boolean =
    lengthMs > 30_000L && playedMs >= minOf(lengthMs / 2, 240_000L)

/**
 * Whether a song is scrobbled, by the owner's own rule (Settings → Last.fm): played for [percent]
 * of it or [minutes] (0 = no time limit), whichever comes first, and longer than [minLengthSec].
 * The defaults (50, 4, 30) are [countsAsPlay]; play counts and Stats always use [countsAsPlay].
 * Same as the Windows app's `counts_as_scrobble`.
 */
fun countsAsScrobble(playedMs: Long, lengthMs: Long, percent: Int, minutes: Int, minLengthSec: Int): Boolean {
    if (lengthMs <= 0L || lengthMs <= minLengthSec.coerceAtLeast(0) * 1000L) return false
    val byShare = lengthMs * percent.coerceIn(1, 100) / 100
    val need = if (minutes > 0) minOf(byShare, minutes * 60_000L) else byShare
    return playedMs >= need
}

/** The scrobble rule's choices, as Settings → Last.fm offers them on every app. */
object ScrobbleChoices {
    val PERCENTS = listOf(25, 50, 75, 90)
    /** 0 = no time limit. */
    val MINUTES = listOf(1, 2, 4, 0)
    val SHORTEST_SEC = listOf(30, 60, 120)
    const val DEFAULT_PERCENT = 50
    const val DEFAULT_MINUTES = 4
    const val DEFAULT_SHORTEST_SEC = 30

    /** "A song is scrobbled once you've played half of it or 4 minutes, whichever comes first." */
    fun describe(percent: Int, minutes: Int, shortestSec: Int): String {
        val share = when (percent) { 50 -> "half of it"; 25 -> "a quarter of it"; 75 -> "three quarters of it"; else -> "$percent% of it" }
        val time = when (minutes) { 0 -> ""; 1 -> " or 1 minute, whichever comes first"; else -> " or $minutes minutes, whichever comes first" }
        val short = if (shortestSec % 60 == 0) "${shortestSec / 60} min" else "$shortestSec s"
        return "A song is scrobbled once you've played $share$time. Songs of $short or less aren't scrobbled. " +
            "Play counts in Stats keep the usual rule (half a song or 4 minutes)."
    }
}

/**
 * [linkedShuffle] for songs named by string ids (the iPhone app: generic Kotlin functions don't
 * reach Swift well). [artists] runs alongside [ids]; returns the ids in play order.
 */
fun linkedShuffleIds(ids: List<String>, artists: List<String>, groups: List<List<String>>, smart: Boolean): List<String> {
    val index = ids.withIndex().associate { (i, id) -> id to i.toLong() }
    val numbered = groups.map { g -> g.mapNotNull { index[it] } }
    return linkedShuffle(ids.indices.toList(), numbered, { it.toLong() }, { artists.getOrElse(it) { "" } }, smart).map { ids[it] }
}
