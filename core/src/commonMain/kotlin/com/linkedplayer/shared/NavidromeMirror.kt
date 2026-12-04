package com.linkedplayer.shared

/**
 * "Copy to Navidrome": favorites become stars and playlists become ordinary playlists on the
 * server, so Navidrome's own pages and other Subsonic apps see them. One way only: the hidden sync
 * data stays what the apps read, so links, playlist images and the rest are untouched, and nothing
 * changed in Navidrome comes back.
 *
 * Copied playlists are found again by their description, [MARK] + the app's playlist id, so a
 * renamed playlist keeps its server copy. Stars set some other way are left alone: only stars this
 * device set itself ([lastSongs] / [lastAlbums], what it starred last time) are ever removed.
 */
object NavidromeMirror {
    const val MARK = "Linked Player playlist "

    /** A playlist on the server, as getPlaylists lists it. */
    data class ServerPlaylist(val id: String, val name: String, val comment: String, val songCount: Int)

    /** Give server playlist [serverId] (null: make a new one) the name and songs of app playlist [appId]. */
    data class Write(val serverId: String?, val appId: String, val name: String, val songs: List<String>)

    data class Plan(
        val star: List<String>,
        val unstar: List<String>,
        val starAlbums: List<String>,
        val unstarAlbums: List<String>,
        val writes: List<Write>,
        /** (server playlist id, new name) */
        val renames: List<Pair<String, String>>,
        val deletes: List<String>,
    ) {
        val isEmpty: Boolean get() =
            star.isEmpty() && unstar.isEmpty() && starAlbums.isEmpty() && unstarAlbums.isEmpty() &&
                writes.isEmpty() && renames.isEmpty() && deletes.isEmpty()
    }

    /** A short fingerprint of a song list, to know whether a copied playlist needs writing again. */
    fun songsHash(songs: List<String>): String {
        var h = 0x811c9dc5.toInt()
        for (s in songs) {
            for (ch in s) { h = (h xor ch.code) * 0x01000193 }
            h = (h xor 0x2c) * 0x01000193
        }
        return songs.size.toString() + ":" + (h.toLong() and 0xffffffffL).toString(16)
    }

    /** A fingerprint of everything the copy depends on, to skip the work when nothing changed. */
    fun dataHash(data: SyncData): String = songsHash(
        data.favorites + listOf("|") + data.favoriteAlbums + listOf("|") +
            data.playlists.flatMap { listOf(it.id, it.name) + it.songs + "|" }
    )

    fun appIdOf(comment: String): String? = comment.takeIf { it.startsWith(MARK) }?.removePrefix(MARK)?.trim()?.ifEmpty { null }

    /**
     * What to change on the server. [starred]/[starredAlbums]: what's starred there now.
     * [written]: app playlist id → [songsHash] of what this device last wrote to its copy.
     */
    fun plan(
        data: SyncData,
        starred: Set<String>,
        starredAlbums: Set<String>,
        lastSongs: Set<String>,
        lastAlbums: Set<String>,
        server: List<ServerPlaylist>,
        written: Map<String, String>,
    ): Plan {
        val favs = data.favorites.toSet()
        val albums = data.favoriteAlbums.toSet()
        val copies = server.mapNotNull { p -> appIdOf(p.comment)?.let { it to p } }
        val byApp = copies.groupBy({ it.first }, { it.second })
        val appIds = data.playlists.map { it.id }.toSet()
        val writes = mutableListOf<Write>()
        val renames = mutableListOf<Pair<String, String>>()
        val deletes = mutableListOf<String>()
        for (p in data.playlists) {
            val mine = byApp[p.id].orEmpty()
            val copy = mine.firstOrNull()
            mine.drop(1).forEach { deletes += it.id } // two devices made one at the same moment
            if (copy == null) {
                writes += Write(null, p.id, p.name, p.songs)
                continue
            }
            if (copy.name != p.name) renames += copy.id to p.name
            if (copy.songCount != p.songs.size || written[p.id] != songsHash(p.songs)) writes += Write(copy.id, p.id, p.name, p.songs)
        }
        for ((appId, list) in byApp) if (appId !in appIds) list.forEach { deletes += it.id }
        return Plan(
            star = data.favorites.filter { it !in starred },
            unstar = lastSongs.filter { it !in favs && it in starred },
            starAlbums = data.favoriteAlbums.filter { it !in starredAlbums },
            unstarAlbums = lastAlbums.filter { it !in albums && it in starredAlbums },
            writes = writes,
            renames = renames,
            deletes = deletes,
        )
    }
}
