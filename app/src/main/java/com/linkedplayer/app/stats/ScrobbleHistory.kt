package com.linkedplayer.app.stats

import android.content.Context
import androidx.core.content.edit
import com.linkedplayer.app.server.Packed
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.shared.HistoryItem
import com.linkedplayer.shared.HistoryShare
import java.io.File
import java.io.FileWriter

/**
 * Your whole Last.fm listening history, kept on the phone so Listening Stats can combine it with
 * the plays counted in this app (on any device, through server sync).
 *
 * Stored in `filesDir/lastfm_scrobbles.tsv`, oldest first, one scrobble a line:
 * time (epoch seconds) TAB artist TAB title TAB album. The first import reads everything
 * (200 scrobbles a request); later ones only ask for what's newer.
 */
object ScrobbleHistory {
    data class Scrobble(val time: Long, val artist: String, val title: String, val album: String)

    private fun file(context: Context) = File(context.filesDir, "lastfm_scrobbles.tsv")
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("lastfm_history", Context.MODE_PRIVATE)

    fun lastImport(context: Context): Long = prefs(context).getLong("lastImport", 0L)
    fun count(context: Context): Int = prefs(context).getInt("count", 0)

    private fun append(context: Context, scrobbles: List<Scrobble>) {
        fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')
        FileWriter(file(context), true).buffered().use { w ->
            for (it in scrobbles) w.write("${it.time}\t${clean(it.artist)}\t${clean(it.title)}\t${clean(it.album)}\n")
        }
    }

    fun read(context: Context): List<Scrobble> = runCatching {
        // Names repeat a lot in a long history: keep one copy of each string.
        val names = HashMap<String, String>()
        fun one(x: String) = names.getOrPut(x) { x }
        val out = ArrayList<Scrobble>(maxOf(16, count(context)))
        file(context).bufferedReader().useLines { lines ->
            for (line in lines) {
                val p = line.split('\t')
                if (p.size < 3) continue
                val time = p[0].toLongOrNull() ?: continue
                out += Scrobble(time, one(p[1]), one(p[2]), one(p.getOrElse(3) { "" }))
            }
        }
        out
    }.getOrDefault(emptyList())

    /**
     * Brings in scrobbles newer than the last import (all of them the first time). Blocks; reports
     * (page, pages) to [progress]. Returns how many new scrobbles arrived.
     */
    fun update(context: Context, client: LastFm, progress: (Int, Int) -> Unit): Int {
        val user = client.username ?: throw LastFmException(9, "Not signed in to Last.fm")
        val p = prefs(context)
        if (p.getString("user", null) != user) {
            // Another account: start over.
            file(context).delete()
            p.edit { clear().putString("user", user) }
        }
        val newest = p.getLong("newest", 0L)
        val fresh = client.scrobblesSince(if (newest > 0) newest + 1 else 0L, progress)
            .filter { it.time > newest }
            .distinctBy { it.time }
            .sortedBy { it.time }
        if (fresh.isNotEmpty()) {
            append(context, fresh)
        }
        p.edit {
            putLong("newest", maxOf(newest, fresh.lastOrNull()?.time ?: 0L))
            putInt("count", p.getInt("count", 0) + fresh.size)
            putLong("lastImport", System.currentTimeMillis())
        }
        return fresh.size
    }

    // ---- Shared through the server (HistoryShare, in :core), so it's imported from Last.fm once ----

    private const val PACK = "IPH1:"

    /**
     * Takes the history from the server, when another device already imported it and this phone
     * has none. Blocks. Returns how many scrobbles arrived (0 if the server has none for [user]).
     */
    fun fetchFromServer(context: Context, user: String, progress: (Int, Int) -> Unit): Int {
        val server = RemoteLibrary.server(context)
        if (server == null || count(context) > 0) return 0
        val parts = server.hiddenPlaylists(HistoryShare.PREFIX)
            .mapNotNull { (name, id) -> HistoryShare.partOf(name)?.let { it to id } }
            .sortedBy { it.first }
        if (parts.isEmpty()) return 0
        var items = emptyList<HistoryItem>()
        parts.forEachIndexed { i, (_, id) ->
            progress(i, parts.size)
            val text = server.hiddenText(id)
            if (!text.startsWith(PACK)) return@forEachIndexed
            val part = HistoryShare.decode(Packed.unpack(PACK, text))
            if (part.user.equals(user, ignoreCase = true)) items = HistoryShare.merge(items, part.items)
        }
        if (items.isEmpty()) return 0
        file(context).delete()
        append(context, items.map { Scrobble(it.time, it.artist, it.title, it.album) })
        prefs(context).edit {
            putString("user", user)
            putLong("newest", items.last().time)
            putInt("count", items.size)
            putString("shared", HistoryShare.parts(user, items).joinToString(",") { "${it.part}:${it.items.size}" })
        }
        return items.size
    }

    /**
     * Puts the history on the server for the other devices: only the parts this phone has more of
     * than it last put there (normally just the newest). Blocks.
     */
    fun shareToServer(context: Context, user: String) {
        val server = RemoteLibrary.server(context) ?: return
        val p = prefs(context)
        val shared = p.getString("shared", "")!!.split(',').mapNotNull { e ->
            val kv = e.split(':'); if (kv.size == 2) kv[0].toIntOrNull()?.let { it to (kv[1].toIntOrNull() ?: 0) } else null
        }.toMap().toMutableMap()
        val items = read(context).map { HistoryItem(it.time, it.artist, it.title, it.album) }
        val parts = HistoryShare.parts(user, items)
        if (parts.none { (shared[it.part] ?: 0) < it.items.size }) return
        val existing = server.hiddenPlaylists(HistoryShare.PREFIX)
        for (part in parts) {
            if ((shared[part.part] ?: 0) >= part.items.size) continue
            val name = HistoryShare.nameFor(part.part)
            server.writeHidden(existing[name], name, Packed.pack(PACK, HistoryShare.encode(part)))
            shared[part.part] = part.items.size
            p.edit { putString("shared", shared.entries.joinToString(",") { "${it.key}:${it.value}" }) }
        }
    }
}
