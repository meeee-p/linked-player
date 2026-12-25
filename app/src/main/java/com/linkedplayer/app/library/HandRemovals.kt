package com.linkedplayer.app.library

import android.content.Context
import com.linkedplayer.app.common.objects
import com.linkedplayer.shared.SyncData
import com.linkedplayer.shared.SyncRemoval
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Songs this phone took out of Favorite Songs or a playlist by hand ([SyncData.removed]), so a
 * sync lets the removal through even when it's many songs at once: the merge's safety net
 * otherwise takes that for a device that can't see the songs and puts them back. Phone song ids,
 * turned into server ids when the sync data is made; kept [SyncData.REMOVAL_DAYS] days in
 * `filesDir/sync_removed.json`.
 */
object HandRemovals {
    data class Entry(val list: String, val songId: Long, val at: Long)

    private const val FILE = "sync_removed.json"
    private val lock = Any()

    /** [songIds] were taken out of [list] (a playlist id or [SyncData.FAVORITES_LIST]) just now. */
    fun note(context: Context, list: String, songIds: Collection<Long>) {
        if (songIds.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val keepFrom = now - SyncData.REMOVAL_DAYS * 24L * 3600 * 1000
            val ids = songIds.toSet()
            val entries = read(context).filter { it.at >= keepFrom && !(it.list == list && it.songId in ids) } +
                ids.map { Entry(list, it, now) }
            val array = JSONArray()
            for (e in entries) array.put(JSONObject().put("list", e.list).put("id", e.songId).put("at", e.at))
            runCatching { File(context.filesDir, FILE).writeText(array.toString()) }
        }
    }

    fun read(context: Context): List<Entry> = synchronized(lock) {
        runCatching {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return emptyList()
            val a = JSONArray(f.readText())
            a.objects().map { Entry(it.getString("list"), it.getLong("id"), it.getLong("at")) }
        }.getOrDefault(emptyList())
    }

    /**
     * This phone's removals as sync data: only songs still out of their list (one added back, or
     * restored with Undo, no longer counts), named by [songKey] (server id; null = not on the server).
     */
    fun forSync(context: Context, favorites: List<Long>, playlists: Map<String, List<Long>>, songKey: (Long) -> String?): List<SyncRemoval> {
        val fav = favorites.toSet()
        val lists = playlists.mapValues { it.value.toSet() }
        return read(context).mapNotNull { e ->
            val now = if (e.list == SyncData.FAVORITES_LIST) fav else lists[e.list] ?: return@mapNotNull null
            if (e.songId in now) return@mapNotNull null
            songKey(e.songId)?.let { SyncRemoval(e.list, it, e.at) }
        }.distinctBy { it.list to it.song }
    }
}
