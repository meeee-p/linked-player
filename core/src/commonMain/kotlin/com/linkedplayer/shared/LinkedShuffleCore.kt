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
 *   towards what you haven't heard in a while: see [ShuffleFreshness].
 */
fun <T> linkedShuffle(
    items: List<T>,
    groups: List<List<Long>>,
    id: (T) -> Long,
    artist: (T) -> String,
    smart: Boolean,
    random: Random = Random.Default,
    lastPlayedSec: ((T) -> Long)? = null,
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
    if (lastPlayedSec != null) {
        // A block was last heard when its most recently played song was.
        val last = blocks.map { b -> b.maxOf(lastPlayedSec) }
        return ShuffleFreshness.order(blocks, last, { nameKey(artist(it.first())) }, random).flatten()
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
 * Smart Shuffle with play times: songs you haven't heard in a while come first more often, artists
 * stay spread out, and every press still gives a new order. Built for long playlists that get
 * reshuffled after a hundred or two songs: the whole playlist comes round in about one and a half to
 * two times the fewest shuffles possible, where a plain shuffle leaves some songs waiting for weeks.
 *
 * - **Weight** ([weight]): how long ago a block played *compared to the rest of the list*, not in
 *   days, so it works the same at 20 songs a day or 200. [rank] r is the share of the list heard
 *   more recently (1 = never played or heard longest ago, 0 = just played; ties share), and the
 *   weight is 1 + 1000·r⁶: the least recently heard part of the list is strongly favoured, the rest
 *   barely differs from a plain shuffle.
 * - **Order**: each block draws u^(1/weight) (u random in 0..1), highest first (a weighted shuffle).
 * - **Spacing**: going down that order, an artist with k of the n blocks waits n/(2k) places
 *   (at least 1) before playing again, so the same artist doesn't play twice in a row and a big
 *   artist keeps its share of the start of the list; when only one artist is left, it repeats.
 *
 * Tuned with a simulation (1000 songs, reshuffled every 100-200; ShuffleFreshnessTest has the
 * short version): stronger weights got through the list faster but brought the same songs back
 * together, like a fixed rotation. Same as the Windows app's `shuffle.rs`.
 */
object ShuffleFreshness {
    const val STRENGTH = 1000.0
    const val POWER = 6

    fun weight(rank: Double): Double = 1.0 + STRENGTH * rank.coerceIn(0.0, 1.0).pow(POWER)

    /** For each time in [lastPlayed] (0 = never): the share of the others heard more recently. */
    fun rank(lastPlayed: List<Long>): List<Double> {
        if (lastPlayed.size < 2) return lastPlayed.map { 1.0 }
        val sorted = lastPlayed.map { it.coerceAtLeast(0L) }.sorted()
        return lastPlayed.map { t ->
            // Songs heard longer ago than this one (never played counts as longest ago).
            var lo = 0; var hi = sorted.size
            val key = t.coerceAtLeast(0L)
            while (lo < hi) { val mid = (lo + hi) / 2; if (sorted[mid] < key) lo = mid + 1 else hi = mid }
            1.0 - lo.toDouble() / (sorted.size - 1)
        }
    }

    /** [items] with their [lastPlayed] times in Smart Shuffle order (see above). */
    fun <T> order(items: List<T>, lastPlayed: List<Long>, artist: (T) -> String, random: Random): List<T> {
        val n = items.size
        val weights = rank(lastPlayed).map(::weight)
        // Each artist's items, best draw first.
        val queues = LinkedHashMap<String, ArrayList<Pair<Double, T>>>()
        items.forEachIndexed { i, item ->
            queues.getOrPut(artist(item)) { ArrayList() }.add(random.nextDouble().pow(1.0 / weights[i]) to item)
        }
        val names = queues.keys.toList()
        val lists = names.map { name -> queues.getValue(name).sortedByDescending { it.first } }
        val gaps = lists.map { maxOf(1, n / (2 * it.size)) }
        val next = IntArray(lists.size)
        // Artists ready to play, by their best remaining draw; artists waiting, by the place they're free at.
        val ready = Heap<Int> { a, b -> lists[b][next[b]].first.compareTo(lists[a][next[a]].first) }
        val freeAt = IntArray(lists.size)
        val waiting = Heap<Int> { a, b -> freeAt[a].compareTo(freeAt[b]) }
        lists.indices.forEach(ready::add)
        val out = ArrayList<T>(n)
        while (out.size < n) {
            while (waiting.size > 0 && freeAt[waiting.peek()] <= out.size) ready.add(waiting.poll())
            // Nothing else to play: the artist that's free soonest plays again early.
            val a = if (ready.size > 0) ready.poll() else waiting.poll()
            out.add(lists[a][next[a]].second)
            next[a]++
            if (next[a] < lists[a].size) {
                freeAt[a] = out.size + gaps[a]
                waiting.add(a)
            }
        }
        return out
    }
}

/** A small binary heap (Kotlin's common library has none): [compare] < 0 means a comes out first. */
internal class Heap<T>(private val compare: (T, T) -> Int) {
    private val items = ArrayList<T>()
    val size: Int get() = items.size
    fun peek(): T = items[0]
    fun add(x: T) {
        items.add(x)
        var i = items.size - 1
        while (i > 0) {
            val p = (i - 1) / 2
            if (compare(items[i], items[p]) >= 0) break
            val t = items[i]; items[i] = items[p]; items[p] = t; i = p
        }
    }
    fun poll(): T {
        val top = items[0]
        val last = items.removeAt(items.size - 1)
        if (items.isNotEmpty()) {
            items[0] = last
            var i = 0
            while (true) {
                val l = 2 * i + 1; val r = l + 1
                var m = i
                if (l < items.size && compare(items[l], items[m]) < 0) m = l
                if (r < items.size && compare(items[r], items[m]) < 0) m = r
                if (m == i) break
                val t = items[i]; items[i] = items[m]; items[m] = t; i = m
            }
        }
        return top
    }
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
 * reach Swift well). [artists] and [lastPlayedSec] (epoch seconds, 0 = never; empty = not known)
 * run alongside [ids]; returns the ids in play order.
 */
fun linkedShuffleIds(
    ids: List<String>, artists: List<String>, groups: List<List<String>>, smart: Boolean,
    lastPlayedSec: List<Long>,
): List<String> {
    val index = ids.withIndex().associate { (i, id) -> id to i.toLong() }
    val numbered = groups.map { g -> g.mapNotNull { index[it] } }
    val last: ((Int) -> Long)? = if (lastPlayedSec.isEmpty()) null else { i -> lastPlayedSec.getOrElse(i) { 0L } }
    return linkedShuffle(
        ids.indices.toList(), numbered, { it.toLong() }, { artists.getOrElse(it) { "" } }, smart,
        lastPlayedSec = last,
    ).map { ids[it] }
}
