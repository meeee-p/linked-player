package com.linkedplayer.app.library

import com.linkedplayer.app.BuildConfig
import com.linkedplayer.app.common.objects
import com.linkedplayer.app.common.text
import com.linkedplayer.app.common.urlEncoded
import com.linkedplayer.app.common.webRequest
import com.linkedplayer.app.ui.parts.ArtSearch
import java.io.IOException
import kotlin.math.abs
import org.json.JSONObject

/** Looks albums and songs up in MusicBrainz, the free music encyclopedia, and covers in its Cover Art Archive. Blocking. */
internal object MusicBrainz {
    class Track(val disc: Int, val number: Int, val title: String, val artist: String, val lengthMs: Long)
    class Release(
        val id: String, val title: String, val artist: String, val year: String?,
        val genre: String?, val tracks: List<Track>, val hasFrontArt: Boolean,
    )

    private var lastRequest = 0L

    /** MusicBrainz asks for at most one request a second and a User-Agent that says who we are. */
    @Synchronized
    private fun ask(path: String): JSONObject {
        val wait = lastRequest + 1100 - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        lastRequest = System.currentTimeMillis()
        return webRequest(
            "https://musicbrainz.org/ws/2/$path",
            userAgent = "LinkedPlayer/${BuildConfig.VERSION_NAME} ( https://github.com/meeee-p/linked-player )",
        ) {
            if (it.responseCode == 503) {
                Thread.sleep(2000)
                throw IOException("MusicBrainz is busy")
            }
            JSONObject(it.text())
        }
    }

    private fun q(s: String) = "\"" + s.replace("\\", " ").replace("\"", " ") + "\""

    /** A name to compare by: only its letters and digits. */
    private fun key(s: String): String = Dedup.lettersOnly(s.lowercase(), "")

    private fun credit(o: JSONObject): String =
        o.optJSONArray("artist-credit").objects().joinToString("") { it.optString("name") + it.optString("joinphrase") }

    /** Finds the release that best matches an album and returns its tracks. */
    fun findRelease(albumTitle: String, artist: String?, trackCount: Int): Release? {
        var query = "release:${q(albumTitle)}"
        if (!artist.isNullOrBlank() && artist != UNKNOWN_ARTIST) query += " AND artist:${q(artist)}"
        val found = ask("release/?fmt=json&limit=15&query=" + urlEncoded(query)).optJSONArray("releases").objects()
        val candidates = found.filter { it.optInt("score") >= 80 && key(it.optString("title")) == key(albumTitle) }
            .ifEmpty { found.filter { it.optInt("score") >= 95 } }
        val best = candidates.minByOrNull { r ->
            val countPenalty = if (r.optInt("track-count") == trackCount) 0 else 10
            val official = if (r.optString("status") == "Official") 0 else 5
            val date = r.optString("date").take(4).toIntOrNull() ?: 9999
            countPenalty * 100_000 + official * 10_000 + date
        } ?: return null
        val id = best.getString("id")
        val r = ask("release/$id?fmt=json&inc=recordings+artist-credits+genres+release-groups")
        val tracks = r.optJSONArray("media").objects().flatMap { disc ->
            disc.optJSONArray("tracks").objects().map { t ->
                val recording = t.optJSONObject("recording")
                Track(
                    disc = disc.optInt("position", 1),
                    number = t.optString("number").toIntOrNull() ?: t.optInt("position"),
                    title = t.optString("title"),
                    artist = credit(t).ifBlank { recording?.let(::credit).orEmpty() },
                    lengthMs = t.optLong("length", recording?.optLong("length") ?: 0L),
                )
            }
        }
        fun topGenre(o: JSONObject?): String? = o?.optJSONArray("genres").objects().maxByOrNull { it.optInt("count") }
            ?.optString("name")?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        val year = (r.optString("date").ifBlank { r.optJSONObject("release-group")?.optString("first-release-date").orEmpty() })
            .take(4).takeIf { it.length == 4 }
        return Release(
            id = id,
            title = r.optString("title"),
            artist = credit(r),
            year = year,
            genre = topGenre(r) ?: topGenre(r.optJSONObject("release-group")),
            tracks = tracks,
            hasFrontArt = r.optJSONObject("cover-art-archive")?.optBoolean("front") == true,
        )
    }

    /** For a song with no album: finds its recording and the release it first came out on. */
    fun findSong(title: String, artist: String?): Pair<Release, Track>? {
        var query = "recording:${q(title)}"
        if (!artist.isNullOrBlank() && artist != UNKNOWN_ARTIST) query += " AND artist:${q(artist)}"
        val recs = ask("recording/?fmt=json&limit=5&query=" + urlEncoded(query)).optJSONArray("recordings").objects()
        val rec = recs.firstOrNull { it.optInt("score") >= 90 && key(it.optString("title")) == key(title) } ?: return null
        val rel = rec.optJSONArray("releases").objects().minByOrNull { it.optString("date").take(4).toIntOrNull() ?: 9999 } ?: return null
        val media = rel.optJSONArray("media")?.optJSONObject(0)
        val track = media?.optJSONArray("track")?.optJSONObject(0)
        val mbTrack = Track(
            disc = media?.optInt("position", 1) ?: 1,
            number = track?.optString("number")?.toIntOrNull() ?: 0,
            title = rec.optString("title"),
            artist = credit(rec),
            lengthMs = rec.optLong("length"),
        )
        val release = Release(
            id = rel.optString("id"), title = rel.optString("title"),
            artist = credit(rel).ifBlank { credit(rec) },
            year = rel.optString("date").take(4).takeIf { it.length == 4 },
            genre = null, tracks = listOf(mbTrack), hasFrontArt = true,
        )
        return release to mbTrack
    }

    /** Matches the album's songs to the release's tracks: by title, then track number, then length. */
    fun match(songs: List<Song>, release: Release): Map<Long, Track> {
        val out = HashMap<Long, Track>()
        val free = release.tracks.toMutableList()
        fun take(song: Song, t: Track) { out[song.id] = t; free.remove(t) }
        for (s in songs) {
            if (InfoField.Title in TagSuggest.missing(s)) continue
            free.firstOrNull { key(it.title) == key(s.title) }?.let { take(s, it) }
        }
        for (s in songs.filter { it.id !in out && it.trackNumber > 0 }) {
            val disc = if (s.disc > 0) s.disc else 1
            free.firstOrNull { it.number == s.trackNumber && it.disc == disc }
                ?.takeIf { it.lengthMs <= 0 || s.durationMs <= 0 || abs(it.lengthMs - s.durationMs) < 5000 }
                ?.let { take(s, it) }
        }
        for (s in songs.filter { it.id !in out && it.durationMs > 0 }) {
            val close = free.filter { it.lengthMs > 0 && abs(it.lengthMs - s.durationMs) < 2500 }
            if (close.size == 1) take(s, close[0])
        }
        return out
    }

    /** The release's front cover from the Cover Art Archive, or null. */
    fun coverArt(releaseId: String): ByteArray? = try {
        ArtSearch.download("https://coverartarchive.org/release/$releaseId/front-500")
    } catch (e: Exception) {
        null
    }
}
