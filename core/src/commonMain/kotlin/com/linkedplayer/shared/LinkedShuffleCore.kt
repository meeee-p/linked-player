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
 * [linkedShuffle] for songs named by string ids (the iPhone app: generic Kotlin functions don't
 * reach Swift well). [artists] runs alongside [ids]; returns the ids in play order.
 */
fun linkedShuffleIds(ids: List<String>, artists: List<String>, groups: List<List<String>>, smart: Boolean): List<String> {
    val index = ids.withIndex().associate { (i, id) -> id to i.toLong() }
    val numbered = groups.map { g -> g.mapNotNull { index[it] } }
    return linkedShuffle(ids.indices.toList(), numbered, { it.toLong() }, { artists.getOrElse(it) { "" } }, smart).map { ids[it] }
}
