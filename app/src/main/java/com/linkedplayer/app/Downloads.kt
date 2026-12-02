package com.linkedplayer.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * Downloads server songs to the phone with Android's download manager (so it carries on in the
 * background, with a progress notification). Files go to Music/Linked Player/, named by the user's template (see [DownloadNames]),
 * where other apps can play them too. In this app a downloaded song stays the same library entry
 * as the server song — it just plays from the phone, offline — so links, favorites and play counts
 * carry over and the song isn't listed twice.
 */
object Downloads {
    /** Part of every download's path; used to hide the files from the phone-songs list. */
    const val FOLDER_MARKER = "/Linked Player/"
    /** Where downloads went before the app was renamed (Inorder Player): hidden from phone songs too. */
    const val OLD_FOLDER_MARKER = "/Inorder Player/"

    enum class State { Pending, Done, Failed }

    /** Song id -> download manager id. */
    private var ids: Map<Long, Long> = emptyMap()
    /** Download manager ids only grow, so a bigger one means a more recent download. */
    fun orderOf(songId: Long): Long = ids[songId] ?: 0L

    /** Song id -> state, for the screens. */
    var states by mutableStateOf<Map<Long, State>>(emptyMap())
        private set
    private var loaded = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    private fun manager(context: Context) =
        context.applicationContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val json = try {
            JSONObject(prefs(context).getString("ids", "{}") ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
        ids = json.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to json.getLong(k) } }.toMap()
        refresh(context)
    }

    private fun save(context: Context) {
        val json = JSONObject()
        ids.forEach { (song, dl) -> json.put(song.toString(), dl) }
        prefs(context).edit().putString("ids", json.toString()).apply()
    }

    val pendingCount: Int get() = states.values.count { it == State.Pending }
    val doneCount: Int get() = states.values.count { it == State.Done }

    fun state(songId: Long): State? = states[songId]

    /** Re-reads every download's status from the download manager. */
    fun refresh(context: Context) {
        load(context)
        if (ids.isEmpty()) {
            states = emptyMap()
            return
        }
        val byDl = ids.entries.associate { (song, dl) -> dl to song }
        val out = HashMap<Long, State>()
        val query = DownloadManager.Query().setFilterById(*ids.values.toLongArray())
        manager(context).query(query)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val statusCol = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            while (c.moveToNext()) {
                val song = byDl[c.getLong(idCol)] ?: continue
                out[song] = when (c.getInt(statusCol)) {
                    DownloadManager.STATUS_SUCCESSFUL -> State.Done
                    DownloadManager.STATUS_FAILED -> State.Failed
                    else -> State.Pending
                }
            }
        }
        // Downloads the user cleared from the system's Downloads app are gone.
        val missing = ids.keys - out.keys
        if (missing.isNotEmpty()) {
            ids = ids - missing
            save(context)
        }
        for ((song, st) in out) {
            val was = states[song]
            if (was != st && st != State.Pending && was != null) {
                val title = RemoteLibrary.songs(context).firstOrNull { it.id == song }?.title ?: song.toString()
                if (st == State.Done) com.linkedplayer.shared.DebugLog.info("download", "Downloaded \"$title\"")
                else com.linkedplayer.shared.DebugLog.warn("download", "Download of \"$title\" failed")
            }
        }
        states = out
    }

    /** Where to play a downloaded song from, or null if it isn't fully downloaded. */
    fun localUri(context: Context, songId: Long): Uri? {
        load(context)
        val dl = ids[songId] ?: return null
        // It may have finished since we last looked (e.g. while the app was closed).
        if (states[songId] != State.Done) refresh(context)
        if (states[songId] != State.Done) return null
        return manager(context).getUriForDownloadedFile(dl)
    }

    /** Starts downloading [songs] (server songs only; ones already downloaded are skipped). Returns how many started. */
    fun download(context: Context, songs: List<Song>, multiDiscAlbums: Set<Long> = emptySet(), quality: StreamQuality = StreamQuality.Original): Int {
        load(context)
        val dm = manager(context)
        var started = 0
        com.linkedplayer.shared.DebugLog.info("download", "Asked to download ${songs.size} songs at ${quality.name}")
        val newIds = ids.toMutableMap()
        val template = DownloadNames.template(context)
        for (song in songs) {
            if (!RemoteLibrary.isRemote(song.id)) continue
            val st = states[song.id]
            if (st == State.Done || st == State.Pending) continue
            newIds[song.id]?.let { runCatching { dm.remove(it) } } // retry a failed one
            val track = RemoteLibrary.track(context, song.id) ?: continue
            // Converting only makes sense when the file is better than the chosen quality.
            val q = if (convertible(track, quality)) quality else StreamQuality.Original
            val uri = RemoteLibrary.streamUri(context, song.id, q) ?: continue
            val ext = if (q == StreamQuality.Original) track.suffix.ifBlank { "mp3" } else "mp3"
            val relative = "Linked Player/${DownloadNames.build(song, template, song.albumId in multiDiscAlbums || song.disc > 1)}.$ext"
            val request = DownloadManager.Request(uri)
                .setTitle(song.title)
                .setDescription("${song.artist} · Linked Player")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setAllowedOverMetered(true)
            if (Build.VERSION.SDK_INT >= 29) {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC, relative)
            } else {
                // Older Android needs a storage permission for the shared Music folder; use the app's own folder instead.
                request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MUSIC, relative)
            }
            newIds[song.id] = dm.enqueue(request)
            started++
        }
        ids = newIds
        save(context)
        refresh(context)
        return started
    }

    /** Deletes downloaded copies (the songs stay in your library, streamed again). */
    fun remove(context: Context, songIds: Collection<Long>) {
        load(context)
        val dm = manager(context)
        val toRemove = songIds.mapNotNull { ids[it] }
        if (toRemove.isNotEmpty()) runCatching { dm.remove(*toRemove.toLongArray()) }
        ids = ids - songIds.toSet()
        save(context)
        refresh(context)
    }

    fun removeAll(context: Context) = remove(context, ids.keys.toList())

    private val losslessSuffixes = setOf("flac", "alac", "wav", "aif", "aiff", "wv", "ape")

    /** Whether downloading [t] at [quality] makes a smaller MP3 (lossless, or a higher bitrate than chosen). */
    fun convertible(t: RemoteTrack, quality: StreamQuality): Boolean =
        quality != StreamQuality.Original &&
            (t.suffix.lowercase() in losslessSuffixes || t.suffix.lowercase() == "m4a" && t.bitRate > 400 || t.bitRate > quality.kbps)

    fun isLossless(t: RemoteTrack) = t.suffix.lowercase() in losslessSuffixes

    /** Rough download size in bytes of [songs] at [quality]. */
    fun estimateBytes(context: Context, songs: List<Song>, quality: StreamQuality): Long =
        songs.sumOf { s ->
            val t = RemoteLibrary.track(context, s.id) ?: return@sumOf 0L
            if (convertible(t, quality)) s.durationMs / 1000 * quality.kbps * 125L
            else t.size.takeIf { it > 0 } ?: (s.durationMs / 1000 * t.bitRate.coerceAtLeast(128) * 125L)
        }
}
