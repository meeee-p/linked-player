package com.linkedplayer.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * How often a song has been played.
 * [lastFm] is the count imported from Last.fm at the last sync; [local] counts plays in
 * this app since then. The total is their sum, so plays aren't counted twice after a sync.
 */
data class PlayStat(val lastFm: Int = 0, val local: Int = 0, val lastPlayed: Long = 0) {
    val count: Int get() = lastFm + local
}

/** Play counts, saved on the phone. Shared by the player service and the screens. */
object PlayStats {
    private val LOCK = Any()

    /** Called (on any thread) whenever counts change, so the screens can refresh. */
    @Volatile
    var onChange: (() -> Unit)? = null

    /** Called (on any thread) when a play is counted here or on the watch, so it can be synced. */
    @Volatile
    var onPlayRecorded: (() -> Unit)? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("plays", Context.MODE_PRIVATE)

    fun load(context: Context): Map<Long, PlayStat> = synchronized(LOCK) {
        val json = try {
            JSONObject(prefs(context).getString("stats", "{}") ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
        val map = HashMap<Long, PlayStat>()
        for (key in json.keys()) {
            val arr = json.optJSONArray(key) ?: continue
            val id = key.toLongOrNull() ?: continue
            map[id] = PlayStat(arr.optInt(0), arr.optInt(1), arr.optLong(2))
        }
        map
    }

    fun save(context: Context, stats: Map<Long, PlayStat>) {
        synchronized(LOCK) {
            val json = JSONObject()
            for ((id, s) in stats) {
                if (s.count == 0 && s.lastPlayed == 0L) continue
                json.put(id.toString(), JSONArray().put(s.lastFm).put(s.local).put(s.lastPlayed))
            }
            prefs(context).edit().putString("stats", json.toString()).apply()
        }
        onChange?.invoke()
    }

    /** Changes the counts in one step, so a play counted meanwhile (the player, the watch, a sync) isn't lost. */
    fun update(context: Context, change: (MutableMap<Long, PlayStat>) -> Unit) = synchronized(LOCK) {
        save(context, load(context).toMutableMap().also(change))
    }

    /**
     * One more play of [songId], which started at [startedAtSec] and lasts [durationSec]. The one
     * place plays are recorded (phone player and watch plays): the count, and the [PlayLog] entry
     * that Listening Stats reads.
     */
    fun recordPlay(context: Context, songId: Long, startedAtSec: Long, durationSec: Long = 0) {
        synchronized(LOCK) {
            update(context) { it.addPlay(songId, startedAtSec) }
            PlayLog.append(context, PlayLog.Entry(songId, startedAtSec, durationSec))
        }
        onPlayRecorded?.invoke()
    }

    private fun MutableMap<Long, PlayStat>.addPlay(songId: Long, startedAtSec: Long) {
        val s = this[songId] ?: PlayStat()
        this[songId] = s.copy(local = s.local + 1, lastPlayed = maxOf(s.lastPlayed, startedAtSec))
    }

    /** Plays made on another device (from server sync): counted and logged like this phone's own. */
    fun addSyncedPlays(context: Context, plays: List<PlayLog.Entry>) {
        if (plays.isEmpty()) return
        synchronized(LOCK) {
            update(context) { stats -> for (p in plays) stats.addPlay(p.songId, p.startedSec) }
            PlayLog.appendAll(context, plays)
        }
    }
}

/**
 * Every counted play, with when it started and how long the song is: the raw material for
 * Listening Stats. A small text file (one line per play), kept forever; about 30 bytes a play.
 */
object PlayLog {
    data class Entry(val songId: Long, val startedSec: Long, val durationSec: Long)

    private fun file(context: Context) = java.io.File(context.filesDir, "playlog.csv")

    fun append(context: Context, e: Entry) = appendAll(context, listOf(e))

    fun appendAll(context: Context, entries: List<Entry>) {
        runCatching { file(context).appendText(entries.joinToString("") { "${it.songId},${it.startedSec},${it.durationSec}\n" }) }
    }

    fun read(context: Context): List<Entry> = runCatching {
        file(context).readLines().mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 2) null else Entry(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: 0L, p.getOrNull(2)?.toLongOrNull() ?: 0L)
        }
    }.getOrDefault(emptyList())
}

/** Top songs, artists and albums and listening time over a period, from the [PlayLog]. */
object ListeningStats {
    class Result(
        val plays: Int,
        val seconds: Long,
        val topSongs: List<Pair<Long, Int>>,
        /** Artist name (as filed in the library) → plays. */
        val topArtists: List<Pair<String, Int>>,
        val topAlbums: List<Pair<Long, Int>>,
        /** How many different artists were played. */
        val artistCount: Int,
    )

    /** Plays that started at or after [fromSec]; [songs] gives each song's artist and album. Pure. */
    fun compute(entries: List<PlayLog.Entry>, fromSec: Long, songs: Map<Long, Song>, limit: Int = 10): Result {
        val period = entries.filter { it.startedSec >= fromSec }
        fun <K> top(keys: List<K>): List<Pair<K, Int>> =
            keys.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }
        val known = period.mapNotNull { songs[it.songId] }
        return Result(
            plays = period.size,
            seconds = period.sumOf { e -> e.durationSec.takeIf { it > 0 } ?: ((songs[e.songId]?.durationMs ?: 0L) / 1000) },
            topSongs = top(period.map { it.songId }.filter { it in songs }),
            topArtists = top(known.map { it.libraryArtist }),
            topAlbums = top(known.map { it.albumId }),
            artistCount = known.map { it.libraryArtist }.distinct().size,
        )
    }
}
