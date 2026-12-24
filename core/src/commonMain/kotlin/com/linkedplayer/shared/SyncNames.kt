package com.linkedplayer.shared

/** The sync data names songs (and albums) by their server id; this turns those names back into this device's own. */
object SyncNames {
    /**
     * The songs here for the server names in [keys] (a list from the sync data): this device's copy
     * when it's known ([copyOf]), else the songs [local] (the list as it was here) already had
     * under that name ([nameOf]), else the [serverSong] itself. The middle step keeps your own copy
     * in its place while its server copy isn't matched: with "Hide copies" off, or after the
     * server song went.
     */
    fun <T : Any> songsHere(
        keys: List<String>, local: List<T>, nameOf: (T) -> String?, copyOf: (String) -> T?, serverSong: (String) -> T,
    ): List<T> {
        val named = local.groupBy(nameOf)
        return keys.flatMap { key -> copyOf(key)?.let(::listOf) ?: named[key] ?: listOf(serverSong(key)) }.distinct()
    }

    /**
     * Which linked [groups] (by place in the list) stay on this device: one with a song that isn't on the
     * server, and one with another copy of a song that an earlier group already has. (With "Hide copies"
     * off you can link your own copies and the server's: the same songs in the sync data, where a song can
     * be in one group only.)
     */
    fun <T : Any> groupsOnlyHere(groups: List<List<T>>, nameOf: (T) -> String?): Set<Int> {
        val used = HashMap<String, T>()
        return groups.indices.filter { i ->
            val named = groups[i].map { nameOf(it) to it }
            val stays = named.any { (name, song) -> name == null || used[name].let { it != null && it != song } }
            if (!stays) for ((name, song) in named) used[name!!] = song
            stays
        }.toSet()
    }
}
