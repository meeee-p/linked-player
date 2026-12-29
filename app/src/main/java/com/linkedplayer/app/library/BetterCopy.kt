package com.linkedplayer.app.library

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.edit
import com.linkedplayer.app.server.Offline
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.server.StreamQuality

/**
 * "Play the better copy": when a song is on the phone as a compressed file (MP3, AAC…) and the
 * server has it lossless (FLAC, ALAC…), the server's copy streams instead, while the streaming
 * quality right now is Original. Same as the iPhone app.
 *
 * Which phone files are compressed is found by reading them ([AudioInfoReader.probeFile]) in the
 * background after the library loads ([scan]), and remembered (prefs `better_copy`), so choosing
 * a copy when a song starts never has to open a file.
 */
object BetterCopy {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("better_copy", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled", true)

    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit { putBoolean("enabled", on) }

    /** Phone song id → true if its file is compressed (lossy). */
    @Volatile private var lossy: Map<Long, Boolean>? = null

    private fun known(context: Context): Map<Long, Boolean> {
        lossy?.let { return it }
        val map = HashMap<Long, Boolean>()
        prefs(context).getString("files", "")!!.split(',').forEach { entry ->
            val p = entry.split(':')
            if (p.size == 2) p[0].toLongOrNull()?.let { map[it] = p[1] == "1" }
        }
        lossy = map
        return map
    }

    private fun save(context: Context, map: Map<Long, Boolean>) {
        lossy = map
        prefs(context).edit { putString("files", map.entries.joinToString(",") { "${it.key}:${if (it.value) 1 else 0}" }) }
    }

    private fun serverIsLossless(context: Context, serverId: Long): Boolean =
        RemoteLibrary.track(context, serverId)?.lossless == true

    /**
     * The server song to stream instead of the phone's copy of [id] (a phone song, or a server song
     * shown as its phone copy), or null to play the phone's file as usual.
     */
    fun streamIdFor(context: Context, id: Long): Long? {
        if (!enabled(context)) return null
        val phoneId = if (RemoteLibrary.isRemote(id)) Dedup.phoneCopy[id] ?: return null else id
        val serverId = if (RemoteLibrary.isRemote(id)) id else Dedup.serverCopyOf(id) ?: return null
        if (known(context)[phoneId] != true) return null
        if (RemoteLibrary.currentQuality(context) != StreamQuality.Original) return null
        // Offline: the phone's own copy, of course.
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (cm.activeNetwork == null || Offline.active) return null
        return serverId.takeIf { serverIsLossless(context, it) }
    }

    /**
     * Reads the phone songs that have a lossless copy on the server (once each), to know which are
     * compressed. Blocks: run it in the background.
     */
    fun scan(context: Context, phoneSongs: List<Song>) {
        if (!enabled(context)) return
        val map = HashMap(known(context))
        var changed = 0
        for (song in phoneSongs) {
            if (RemoteLibrary.isRemote(song.id) || map.containsKey(song.id)) continue
            val serverId = Dedup.serverCopyOf(song.id) ?: continue
            if (!serverIsLossless(context, serverId)) continue
            val info = AudioInfoReader.probeFile(context, song) ?: continue
            map[song.id] = !info.lossless
            if (++changed % 50 == 0) save(context, map)
        }
        if (changed > 0) save(context, map)
    }
}
