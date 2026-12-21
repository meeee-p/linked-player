package com.linkedplayer.shared

import kotlin.math.pow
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
 *   With [lastPlayedSec] (when each song last played, epoch seconds, 0 = never), smart also leans
 *   towards what you haven't heard in a while ([ShuffleFreshness]): an artist's songs come in order
 *   of a draw weighted by how long ago each played, and artists heard least recently tend to start
 *   earlier. Still random, so every press gives a new order.
 */
fun <T> linkedShuffle(
    items: List<T>,
    groups: List<List<Long>>,
    id: (T) -> Long,
    artist: (T) -> String,
    smart: Boolean,
    random: Random = Random.Default,
    lastPlayedSec: ((T) -> Long)? = null,
    nowSec: Long = 0,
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
    // A block was last heard when its most recent song played; an artist, likewise.
    val blockLast: ((List<T>) -> Long)? = lastPlayedSec?.let { f -> { b -> b.maxOf(f) } }
    val artistWeight = blockLast?.let { last -> byArtist.mapValues { (_, bs) -> ShuffleFreshness.weight(bs.maxOf(last), nowSec) } }
    val meanWeight = artistWeight?.values?.average() ?: 1.0
    val placed = ArrayList<Pair<Double, List<T>>>(blocks.size)
    for ((key, artistBlocks) in byArtist) {
        val shuffled = if (blockLast == null) artistBlocks.shuffled(random) else ShuffleFreshness.weightedOrder(
            artistBlocks, { ShuffleFreshness.weight(blockLast(it), nowSec) }, random,
        )
        val k = shuffled.size
        // The artist's first song lands somewhere in the first 1/k of the list; artists heard less
        // recently than the others lean towards its start (the same draw, raised to a power > 1).
        val draw = random.nextDouble()
        val offset = (if (artistWeight == null) draw else draw.pow(artistWeight.getValue(key) / meanWeight)) / k
        shuffled.forEachIndexed { i, block ->
            val jitter = (random.nextDouble() - 0.5) * 0.2 / k
            placed.add((i.toDouble() / k + offset + jitter) to block)
        }
    }
    return placed.sortedBy { it.first }.flatMap { it.second }
}

/**
 * Smart Shuffle's lean towards songs and artists you haven't heard in a while. A song's [weight]
 * grows by one for every month since it last played: 1 if it played today, 2 a month ago, about 13
 * a year ago or never. Weights only shift the odds; any song can still come first.
 */
object ShuffleFreshness {
    /** Days counted at most; a song never played counts as this long ago. */
    const val MAX_DAYS = 365.0

    fun weight(lastPlayedSec: Long, nowSec: Long): Double {
        val days = if (lastPlayedSec <= 0L) MAX_DAYS else ((nowSec - lastPlayedSec) / 86_400.0).coerceIn(0.0, MAX_DAYS)
        return 1.0 + days / 30.0
    }

    /** A random order in which heavier items tend to come first (each draw u^(1/weight), highest first). */
    fun <T> weightedOrder(items: List<T>, weight: (T) -> Double, random: Random): List<T> =
        items.map { it to random.nextDouble().pow(1.0 / weight(it).coerceAtLeast(1e-9)) }
            .sortedByDescending { it.second }.map { it.first }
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
 * reach Swift well). [artists] and [lastPlayedSec] (0 = never; empty = not known) run alongside
 * [ids]; returns the ids in play order.
 */
fun linkedShuffleIds(
    ids: List<String>, artists: List<String>, groups: List<List<String>>, smart: Boolean,
    lastPlayedSec: List<Long>, nowSec: Long,
): List<String> {
    val index = ids.withIndex().associate { (i, id) -> id to i.toLong() }
    val numbered = groups.map { g -> g.mapNotNull { index[it] } }
    val last: ((Int) -> Long)? = if (lastPlayedSec.isEmpty()) null else { i -> lastPlayedSec.getOrElse(i) { 0L } }
    return linkedShuffle(
        ids.indices.toList(), numbered, { it.toLong() }, { artists.getOrElse(it) { "" } }, smart,
        lastPlayedSec = last, nowSec = nowSec,
    ).map { ids[it] }
}
