package com.linkedplayer.shared

/**
 * Sync history: a copy of the sync data each day, the last [KEEP] days kept, each in a hidden
 * playlist on the server named "Linked Player sync history (2026-12-04)" (same packing as the sync
 * data itself). The first device to sync on a day saves it. Restoring takes a playlist (or the
 * favorites) from an earlier day and puts it into the next sync, so every device gets it.
 *
 * Restoring only ever adds back: the songs the playlist had that day return, in that day's order,
 * and songs added since stay (after them). That's what recovers lost songs, and it can't be undone
 * by another device's sync (a big removal from one side is ignored on purpose; see SyncMerge).
 */
object SyncHistory {
    const val PREFIX = "Linked Player sync history ("
    const val KEEP = 7

    /** The playlist name for a day ("yyyy-MM-dd"). */
    fun nameFor(day: String): String = "$PREFIX$day)"

    /** The day a sync history playlist is for, or null for any other name. */
    fun dayOf(name: String): String? {
        if (!name.startsWith(PREFIX) || !name.endsWith(")")) return null
        val day = name.substring(PREFIX.length, name.length - 1)
        return day.takeIf { Regex("""\d{4}-\d{2}-\d{2}""").matches(it) }
    }

    /** Of the sync history playlists [byName] (name → id, as the apps list them), the ids to delete so the newest [keep] days stay. */
    fun outdated(byName: Map<String, String>, keep: Int = KEEP): List<String> = days(byName).drop(keep).map { it.first }

    /** Days on the server, newest first (playlist id, day). */
    fun days(byName: Map<String, String>): List<Pair<String, String>> =
        byName.mapNotNull { (name, id) -> dayOf(name)?.let { id to it } }.sortedByDescending { it.second }

    /** How a playlist then compares with now, for the list of what can be restored. */
    data class PlaylistThen(val id: String, val name: String, val songsThen: Int, val missingNow: Int, val deleted: Boolean)

    fun compare(now: SyncData, then: SyncData): List<PlaylistThen> {
        val current = now.playlists.associateBy { it.id }
        return then.playlists.map { p ->
            val c = current[p.id]
            val have = c?.songs?.toSet().orEmpty()
            PlaylistThen(p.id, c?.name ?: p.name, p.songs.size, p.songs.count { it !in have }, c == null)
        }.sortedWith(compareByDescending<PlaylistThen> { it.missingNow > 0 || it.deleted }.thenBy { it.name.lowercase() })
    }

    /** Favorite songs that day that aren't favorites now. */
    fun missingFavorites(now: SyncData, then: SyncData): Int {
        val have = now.favorites.toSet()
        return then.favorites.count { it !in have }
    }

    /** [now] with playlist [id] as it was [then] plus anything added since (a deleted one comes back). */
    fun restorePlaylist(now: SyncData, then: SyncData, id: String): SyncData {
        val old = then.playlists.firstOrNull { it.id == id } ?: return now
        val cur = now.playlists.firstOrNull { it.id == id }
        val restored = if (cur == null) old else {
            val songs = old.songs + cur.songs.filter { it !in old.songs.toSet() }
            val taken = old.groups.flatMap { it.songs }.toSet()
            val groups = old.groups.filter { g -> g.songs.all { it in songs } } +
                cur.groups.filter { g -> g.songs.none { it in taken } }
            cur.copy(songs = songs, groups = SyncMerge.oneGroupPerSong(groups))
        }
        val playlists = if (cur == null) now.playlists + restored else now.playlists.map { if (it.id == id) restored else it }
        return now.copy(playlists = playlists, paths = then.paths + now.paths)
    }

    /** [now] with that day's favorite songs back (in that day's order, newer favorites first). */
    fun restoreFavorites(now: SyncData, then: SyncData): SyncData {
        val back = then.favorites.filter { it !in now.favorites.toSet() }
        if (back.isEmpty()) return now
        return now.copy(favorites = now.favorites + back, paths = then.paths + now.paths)
    }
}
