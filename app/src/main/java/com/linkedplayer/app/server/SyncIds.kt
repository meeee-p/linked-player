package com.linkedplayer.app.server

import android.content.Context
import com.linkedplayer.app.common.replaceText
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Song
import java.io.File

/**
 * Song and album names that are the same on every device: the server's ids. Built on the main
 * thread from the library as loaded; phone songs use their server copy's id ([Dedup.serverCopyOf]).
 */
class SyncIds(private val context: Context, songs: List<Song>, albums: List<Album>) {
    private val songKeys = HashMap<Long, String>()
    private val songByKey = HashMap<String, Long>()
    private val albumKeys = HashMap<Long, String>()
    private val albumByKey = HashMap<String, Long>()

    private val inLibrary = HashSet<Long>()
    private val albumsHere = HashSet<Long>()

    /** Every name asked for so far (an album's id with an "a" in front). */
    private val asked = HashMap<String, String?>()

    init {
        for (s in songs) {
            inLibrary.add(s.id)
            val key = serverKey(s.id) ?: continue
            songKeys[s.id] = key
            songByKey.putIfAbsent(key, s.id)
        }
        for (a in albums) {
            albumsHere.add(a.id)
            val key = a.songs.firstNotNullOfOrNull { s -> serverTrack(s.id)?.albumServerId?.takeIf { it.isNotBlank() } } ?: continue
            albumKeys[a.id] = key
            albumByKey.putIfAbsent(key, a.id)
        }
        rememberPhoneKeys(context, songKeys, albumKeys)
    }

    fun isHere(id: Long): Boolean = id in inLibrary
    fun hasAlbum(id: Long): Boolean = id in albumsHere

    private fun serverTrack(id: Long): RemoteTrack? {
        val serverId = if (RemoteLibrary.isRemote(id)) id else Dedup.serverCopyOf(id) ?: return null
        return RemoteLibrary.track(context, serverId)
    }

    // A server song the server now lists under a new id still has its old one here, so server
    // sync can find it again by its path (instead of treating it as a phone-only song).
    private fun serverKey(id: Long): String? = serverTrack(id)?.serverId ?: RemoteLibrary.serverIdEverSeen(context, id)

    /**
     * The server's id for a song here, or null if it isn't on the server. A phone song whose server
     * copy isn't known right now (storage permission taken away, an SD card out, "Hide copies" off)
     * keeps the server id it last had: otherwise the next sync would read it as taken out of every
     * playlist and pass that on to the other devices.
     */
    fun songKey(id: Long): String? = once("$id") { songKeys[id] ?: serverKey(id) ?: phoneKeys(context)["$id"] }

    /**
     * One answer for the whole sync. A song can get its server copy while a sync runs (the server's
     * song list comes in): a song that wasn't sent as "only on this phone" would then look like one
     * that another device took out, and leave its playlist.
     */
    private fun once(name: String, find: () -> String?): String? {
        if (name !in asked) asked[name] = find()
        return asked[name]
    }

    companion object {
        private var known: HashMap<String, String>? = null
        private fun file(context: Context) = File(context.filesDir, "sync_phone_keys.txt")

        /**
         * Every phone song's and phone album's server id seen so far (`filesDir/sync_phone_keys.txt`,
         * "id<TAB>key" lines, an album's id with an "a" in front).
         */
        @Synchronized
        fun phoneKeys(context: Context): HashMap<String, String> = known ?: HashMap<String, String>().also { map ->
            runCatching {
                file(context).takeIf { it.exists() }?.forEachLine { line ->
                    val tab = line.indexOf('\t')
                    if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            }
            known = map
        }

        @Synchronized
        fun forgetPhoneKeys(context: Context) {
            known = HashMap()
            file(context).delete()
        }

        @Synchronized
        private fun rememberPhoneKeys(context: Context, songs: Map<Long, String>, albums: Map<Long, String>) {
            val map = phoneKeys(context)
            var changed = false
            fun remember(id: String, key: String) { if (map[id] != key) { map[id] = key; changed = true } }
            for ((id, key) in songs) if (id > 0) remember("$id", key)
            for ((id, key) in albums) if (id > 0) remember("a$id", key)
            if (!changed) return
            runCatching {
                file(context).replaceText(map.entries.joinToString("\n") { "${it.key}\t${it.value}" })
            }
        }
    }

    /** The song here for a server id: the one in the library (a phone copy wins), else the server song's id. */
    fun songId(key: String): Long = songByKey[key] ?: Dedup.canonical(RemoteLibrary.songIdFor(key))

    /** This phone's own copy of a server song, or null. */
    fun phoneCopy(key: String): Long? = songId(key).takeIf { it > 0 && songByKey[key] == it }

    fun albumKey(id: Long): String? = once("a$id") { albumKeys[id] ?: phoneKeys(context)["a$id"] }

    /** The phone album a server album is shown as, or null. */
    fun phoneAlbum(key: String): Long? = albumByKey[key]?.takeIf { it > 0 }

    fun albumId(key: String): Long = albumByKey[key] ?: RemoteLibrary.albumIdFor(key)
}
