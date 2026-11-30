package com.linkedplayer.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Keeping the library in step between devices (the Android phone and, later, the iPhone) through
 * the music server.
 *
 * Everything is stored as one [SyncData] document on the server. Songs and albums are named by
 * their *server* ids (the same on every device); artists by [nameKey]. Each device remembers the
 * document as it was after its last sync (the "base"), so a sync is a three-way merge
 * ([SyncMerge.merge]): whatever this device changed since the base wins for that item, everything
 * else comes from the server. That way a song unfavorited on one phone stays unfavorited, instead of
 * coming back from the other phone's copy.
 *
 * Pure Kotlin (no Android), so the iPhone app can use exactly the same format and merge.
 */

/** A linked group: songs (server ids) in play order, and an optional custom bar color (ARGB). */
@Serializable
data class SyncGroup(val id: String, val songs: List<String>, val color: Int? = null)

/** A playlist with its own links. [art] is a small JPEG as base64, or null for the first song's cover. */
@Serializable
data class SyncPlaylist(
    val id: String,
    val name: String,
    /** The playlist's description. (Not called `description`, which Swift classes already have.) */
    @SerialName("description") val summary: String = "",
    val favorite: Boolean = false,
    val songs: List<String> = emptyList(),
    val groups: List<SyncGroup> = emptyList(),
    val art: String? = null,
)

/** A counted play (see [countsAsPlay]): which song, when it started and how long the song is, in seconds. */
@Serializable
data class SyncPlay(val song: String, val start: Long, val length: Long = 0)

/** A History entry (a song that played for 10 seconds or more), at [at] milliseconds. */
@Serializable
data class SyncHistoryEntry(val song: String, val at: Long)

@Serializable
data class SyncData(
    /** Favorite songs, newest first. */
    val favorites: List<String> = emptyList(),
    val favoriteAlbums: List<String> = emptyList(),
    /** Favorite artists by [nameKey]. */
    val favoriteArtists: List<String> = emptyList(),
    /** Library-wide links. */
    val groups: List<SyncGroup> = emptyList(),
    val playlists: List<SyncPlaylist> = emptyList(),
    /** Every counted play, oldest first: play counts, Recently Played and Listening Stats. */
    val plays: List<SyncPlay> = emptyList(),
    /** History, oldest first (the last [HISTORY_MAX]). */
    val history: List<SyncHistoryEntry> = emptyList(),
    /** History was cleared at this time (ms); older entries stay gone on every device. */
    val historyClearedAt: Long = 0,
    /**
     * Where each song in this document is on the server (server id → file path). When the server
     * gives songs new ids (a rescan, a moved library), a song is found again by its path, so
     * playlists, favorites and links don't lose it ([PathMatch], [SyncMerge.mergeKeepingPaths]).
     */
    val paths: Map<String, String> = emptyMap(),
) {
    companion object {
        const val HISTORY_MAX = 500
    }
}

/** The document as stored on the server: [data] plus a revision, so two devices writing at once notice. */
@Serializable
data class SyncEnvelope(
    val format: Int = 1,
    val rev: Long = 0,
    /** Which device wrote this revision (a random id per install). */
    val writer: String = "",
    val data: SyncData = SyncData(),
)

object SyncJson {
    private val json = Json {
        ignoreUnknownKeys = true // newer versions may add fields
        encodeDefaults = false   // smaller documents
        explicitNulls = false
    }

    fun encode(envelope: SyncEnvelope): String = json.encodeToString(SyncEnvelope.serializer(), envelope)
    @Throws(Exception::class)
    fun decode(text: String): SyncEnvelope = json.decodeFromString(SyncEnvelope.serializer(), text)
    fun encodeData(data: SyncData): String = json.encodeToString(SyncData.serializer(), data)
    @Throws(Exception::class)
    fun decodeData(text: String): SyncData = json.decodeFromString(SyncData.serializer(), text)
}

object SyncMerge {
    /**
     * [merge], but songs the server now knows by a new id are found again by their file path first
     * ([current]: the server's songs right now, id → path; empty when unknown). The result names
     * every song's path, so the next device (or the next rescan) can do the same.
     */
    fun mergeKeepingPaths(base: SyncData, local: SyncData, remote: SyncData, current: Map<String, String>): SyncData {
        val known = HashMap<String, String>().apply { putAll(base.paths); putAll(remote.paths); putAll(local.paths) }
        val map = PathMatch.renames(known, current)
        val result = merge(base.renamedSongs(map), local.renamedSongs(map), remote.renamedSongs(map))
        val renamedKnown = known.entries.associate { (id, p) -> (map[id] ?: id) to p }
        val paths = result.songIds().mapNotNull { id -> (current[id] ?: renamedKnown[id])?.let { id to it } }.toMap()
        return result.copy(paths = paths)
    }

    /**
     * Combines what this device has ([local]) with the server's copy ([remote]), given both as
     * they were at this device's last sync ([base]; empty the first time, which simply combines
     * the two). Pure.
     */
    fun merge(base: SyncData, local: SyncData, remote: SyncData): SyncData {
        val clearedAt = maxOf(local.historyClearedAt, remote.historyClearedAt)
        return SyncData(
            favorites = mergeNewestFirst(base.favorites, local.favorites, remote.favorites),
            favoriteAlbums = mergeSet(base.favoriteAlbums, local.favoriteAlbums, remote.favoriteAlbums),
            favoriteArtists = mergeSet(base.favoriteArtists, local.favoriteArtists, remote.favoriteArtists),
            groups = oneGroupPerSong(mergeGroups(base.groups, local.groups, remote.groups)),
            playlists = mergeKeyed(base.playlists, local.playlists, remote.playlists, { it.id }, ::mergePlaylist, alwaysCombine = true),
            plays = (local.plays + remote.plays).distinctBy { it.song to it.start }.sortedBy { it.start },
            history = (local.history + remote.history)
                .filter { it.at > clearedAt }
                .distinctBy { it.song to it.at }
                .sortedBy { it.at }
                .takeLast(SyncData.HISTORY_MAX),
            historyClearedAt = clearedAt,
        )
    }

    /** Is [x] in the result? What this device did with it since the base, else what the server has. */
    private fun <T> keep(x: T, base: Set<T>, local: Set<T>, remote: Set<T>): Boolean =
        if ((x in local) != (x in base)) x in local else x in remote

    /**
     * A safety net: removals that wipe out a big part of a list at once (more than [MASS_REMOVAL]
     * songs and more than a quarter of it) are ignored. That isn't something people do by hand; it's
     * what a device does when it can't see songs (its library not loaded yet, songs whose server ids
     * changed). Better to keep them than to lose a playlist on every device.
     * Returns (local, remote), with such a side's removals undone.
     */
    private fun guardRemovals(base: List<String>, local: List<String>, remote: List<String>): Pair<List<String>, List<String>> {
        val b = base.toSet()
        fun massive(side: List<String>): Boolean {
            val s = side.toSet()
            val removed = b.count { it !in s }
            return removed > MASS_REMOVAL && removed * 4 > b.size
        }
        val keptLocal = if (massive(local)) local + base.filter { it !in local.toSet() } else local
        val keptRemote = if (massive(remote)) remote + base.filter { it !in remote.toSet() } else remote
        return keptLocal to keptRemote
    }

    /** See [guardRemovals]. */
    const val MASS_REMOVAL = 20

    /** A set, kept sorted so the document doesn't change when nothing did. */
    private fun mergeSet(base: List<String>, local: List<String>, remote: List<String>): List<String> {
        val b = base.toSet(); val l = local.toSet(); val r = remote.toSet()
        return (l + r).filter { keep(it, b, l, r) }.sorted()
    }

    /** Favorite songs: newly favorited elsewhere go first (they're the newest), then this device's order. */
    private fun mergeNewestFirst(base: List<String>, localIn: List<String>, remoteIn: List<String>): List<String> {
        val (local, remote) = guardRemovals(base, localIn, remoteIn)
        val b = base.toSet(); val l = local.toSet(); val r = remote.toSet()
        val fromRemote = remote.filter { it !in l && keep(it, b, l, r) }
        val fromLocal = local.filter { keep(it, b, l, r) }
        return (fromRemote + fromLocal).distinct()
    }

    /**
     * A song list in order (a playlist): membership merged song by song, order from this device,
     * and songs added on the other device at the end (where adding puts them), in its order.
     */
    private fun mergeOrdered(base: List<String>, localIn: List<String>, remoteIn: List<String>): List<String> {
        val (local, remote) = guardRemovals(base, localIn, remoteIn)
        val b = base.toSet(); val l = local.toSet(); val r = remote.toSet()
        return (local.filter { keep(it, b, l, r) } + remote.filter { it !in l && keep(it, b, l, r) }).distinct()
    }

    /**
     * Items with an id (playlists, groups): one changed on just one side takes that side's version
     * (including being deleted); changed on both sides, [both] combines them (an item deleted on one
     * side but edited on the other is kept). Order: this device's, then new ones from the server.
     */
    private fun <T> mergeKeyed(
        base: List<T>, local: List<T>, remote: List<T>, id: (T) -> String, both: (T?, T, T) -> T,
        /** Combine with [both] whenever both sides have the item (playlists: so [guardRemovals] always runs). */
        alwaysCombine: Boolean = false,
    ): List<T> {
        val b = base.associateBy(id); val l = local.associateBy(id); val r = remote.associateBy(id)
        val order = (local.map(id) + remote.map(id)).distinct()
        return order.mapNotNull { key ->
            val bv = b[key]; val lv = l[key]; val rv = r[key]
            when {
                alwaysCombine && lv != null && rv != null && lv != rv -> both(bv, lv, rv)
                lv == bv -> rv
                rv == bv -> lv
                lv == null -> rv
                rv == null -> lv
                else -> both(bv, lv, rv)
            }
        }
    }

    private fun mergeGroups(base: List<SyncGroup>, local: List<SyncGroup>, remote: List<SyncGroup>): List<SyncGroup> =
        mergeKeyed(base, local, remote, { it.id }, { _, l, _ -> l }) // a group edited on both sides: this device's

    private fun mergePlaylist(base: SyncPlaylist?, local: SyncPlaylist, remote: SyncPlaylist): SyncPlaylist {
        fun <V> pick(get: (SyncPlaylist) -> V): V =
            if (base != null && get(local) == get(base)) get(remote) else get(local)
        return SyncPlaylist(
            id = local.id,
            name = pick { it.name },
            summary = pick { it.summary },
            favorite = pick { it.favorite },
            songs = mergeOrdered(base?.songs.orEmpty(), local.songs, remote.songs),
            groups = oneGroupPerSong(mergeGroups(base?.groups.orEmpty(), local.groups, remote.groups)),
            art = pick { it.art },
        )
    }

    /** A song can only be in one group: later groups lose songs already linked, and groups under 2 songs go. */
    fun oneGroupPerSong(groups: List<SyncGroup>): List<SyncGroup> {
        val used = HashSet<String>()
        return groups.mapNotNull { g ->
            val songs = g.songs.distinct().filter { it !in used }
            if (songs.size < 2) null else {
                used += songs
                g.copy(songs = songs)
            }
        }
    }
}


/**
 * Finding songs again by their file path when the server's ids change. Paths are compared without
 * case, slashes either way, so "Lossless/Artist/2001 - Album/01 - Song.flac" matches however the
 * server writes it.
 */
object PathMatch {
    fun key(path: String): String = path.replace('\\', '/').trim().trim('/').lowercase()

    /**
     * Old id → new id for every song in [known] (id → path) whose id isn't on the server any more
     * ([current], id → path) but whose path is there under another id. Paths two songs share are skipped.
     */
    fun renames(known: Map<String, String>, current: Map<String, String>): Map<String, String> {
        if (known.isEmpty() || current.isEmpty()) return emptyMap()
        val byKey = HashMap<String, String>()
        val shared = HashSet<String>()
        for ((id, path) in current) {
            val k = key(path)
            if (k.isEmpty()) continue
            if (byKey.put(k, id) != null) shared += k
        }
        val out = HashMap<String, String>()
        for ((id, path) in known) {
            if (id in current) continue
            val k = key(path)
            if (k.isEmpty() || k in shared) continue
            val now = byKey[k] ?: continue
            if (now != id) out[id] = now
        }
        return out
    }
}

/** This document with songs renamed by [map] (old server id → new). */
fun SyncData.renamedSongs(map: Map<String, String>): SyncData {
    if (map.isEmpty()) return this
    fun r(id: String) = map[id] ?: id
    fun rl(list: List<String>) = list.map(::r).distinct()
    fun rg(groups: List<SyncGroup>) = groups.map { it.copy(songs = rl(it.songs)) }
    return copy(
        favorites = rl(favorites),
        groups = rg(groups),
        playlists = playlists.map { it.copy(songs = rl(it.songs), groups = rg(it.groups)) },
        plays = plays.map { it.copy(song = r(it.song)) },
        history = history.map { it.copy(song = r(it.song)) },
        paths = paths.entries.associate { (id, p) -> r(id) to p },
    )
}

/** Every song id this document mentions. */
fun SyncData.songIds(): Set<String> = buildSet {
    addAll(favorites)
    groups.forEach { addAll(it.songs) }
    playlists.forEach { p -> addAll(p.songs); p.groups.forEach { addAll(it.songs) } }
    history.forEach { add(it.song) }
}
