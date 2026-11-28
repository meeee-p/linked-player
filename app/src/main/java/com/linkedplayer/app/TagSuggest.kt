package com.linkedplayer.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/** Where a suggested tag value came from. */
internal enum class SuggestSource(val label: String) {
    Album("from the rest of the album"),
    Path("from the file name"),
    MusicBrainz("from MusicBrainz"),
}

internal data class Suggested(val value: String, val source: SuggestSource)

/**
 * Suggests values for a song's missing tags. Only missing fields get suggestions; nothing is
 * written until the user accepts them.
 */
internal object TagSuggest {
    /** The tags (not artwork) that are missing from [song]. */
    fun missing(song: Song): Set<InfoField> = MissingInfo.fields(song).toSet() - InfoField.Artwork

    // ---- 1. Other songs on the same album ----

    fun fromAlbum(song: Song, album: Album?): Map<InfoField, String> {
        if (album == null || song.album == UNKNOWN_ALBUM || song.album.isBlank()) return emptyMap()
        val others = album.songs.filter { it.id != song.id }
        if (others.isEmpty()) return emptyMap()
        val need = missing(song)
        val out = HashMap<InfoField, String>()
        fun majority(values: List<String>): String? {
            val known = values.map { it.trim() }.filter { it.isNotEmpty() }
            if (known.isEmpty()) return null
            val (value, count) = known.groupingBy { it }.eachCount().maxBy { it.value }
            return value.takeIf { count * 2 > known.size }
        }
        if (InfoField.Year in need) majority(others.map { if (it.year > 0) it.year.toString() else "" })?.let { out[InfoField.Year] = it }
        if (InfoField.Genre in need) majority(others.map { it.genre })?.let { out[InfoField.Genre] = it }
        if (InfoField.AlbumArtist in need) majority(others.map { it.albumArtist })?.let { out[InfoField.AlbumArtist] = it }
        if (InfoField.Artist in need) {
            val artists = others.map { it.artist }.filter { it != UNKNOWN_ARTIST }.distinct()
            if (artists.size == 1) out[InfoField.Artist] = artists[0]
        }
        return out
    }

    // ---- 2. File name and folders ----

    private val ignoredFolders = setOf(
        "storage", "emulated", "0", "sdcard", "self", "music", "download", "downloads", "media", "audio",
        "documents", "inorder player", "linked player", "telegram", "whatsapp", "bluetooth", "recordings",
    )
    private val discFolder = Regex("""(?i)^(cd|disc|disk)\s*\d+$""")
    private val formatTag = Regex("""(?i)\s*[\[(][^\])]*(flac|mp3|320|v0|web|24.?bit|16.?bit|hi.?res|kbps|khz|lossless)[^\])]*[\])]""")
    private val yearPrefix = Regex("""^(\d{4})\s*[-–.]\s*(.+)$""")
    private val yearSuffix = Regex("""^(.+?)\s*[\[(](\d{4})[\])]\s*$""")
    private val trackPrefix = Regex("""^(?:(\d)[-.])?(\d{1,3})(\s*[-._)]\s*|\s+)(.+)$""")

    /** Reads tags out of paths like `Music/Radiohead/1997 - OK Computer/03 - Airbag.flac`. */
    fun fromPath(song: Song): Map<InfoField, String> {
        val path = song.path ?: return emptyMap()
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return emptyMap()
        val stem = parts.last().substringBeforeLast('.')
        var folders = parts.dropLast(1)
        if (folders.lastOrNull()?.let { discFolder.matches(it.trim()) } == true) folders = folders.dropLast(1)
        fun usable(name: String?) = name?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in ignoredFolders }

        // Album folder, with an optional year: "1997 - OK Computer" or "OK Computer (1997)".
        var albumName = usable(folders.lastOrNull())?.replace(formatTag, "")?.trim()
        var year: String? = null
        albumName?.let { a ->
            yearPrefix.find(a)?.let { year = it.groupValues[1]; albumName = it.groupValues[2].trim() }
                ?: yearSuffix.find(a)?.let { albumName = it.groupValues[1].trim(); year = it.groupValues[2] }
        }
        val artistFolder = if (albumName != null) usable(folders.getOrNull(folders.size - 2)) else null

        // File name: "03 - Airbag", "1-03 Airbag", "03. Radiohead - Airbag", "Radiohead - Airbag".
        var track: String? = null
        var rest = stem.trim()
        trackPrefix.find(rest)?.let { m ->
            // "03 Airbag" or "03 - Airbag" is a track number; "15 Step" or "2 + 2 = 5" is a title.
            val separated = m.groupValues[3].isNotBlank()
            val padded = m.groupValues[2].length >= 2 && m.groupValues[2].startsWith("0")
            if (separated || padded || m.groupValues[1].isNotEmpty()) {
                track = m.groupValues[2].trimStart('0').ifEmpty { null }
                rest = m.groupValues[4].trim()
            }
        }
        val pieces = rest.split(" - ").map { it.trim() }.filter { it.isNotEmpty() }
        val title = pieces.lastOrNull()?.replace('_', ' ')?.trim()
        val fileArtist = if (pieces.size >= 2) pieces.first() else null

        val need = missing(song)
        val out = HashMap<InfoField, String>()
        if (InfoField.Title in need && !title.isNullOrBlank() && title != song.title) out[InfoField.Title] = title
        if (InfoField.Track in need && track != null) out[InfoField.Track] = track!!
        if (InfoField.Artist in need) (fileArtist ?: artistFolder)?.let { out[InfoField.Artist] = it }
        if (InfoField.AlbumArtist in need) artistFolder?.let { out[InfoField.AlbumArtist] = it }
        if (InfoField.Album in need) albumName?.takeIf { it.isNotBlank() }?.let { out[InfoField.Album] = it }
        if (InfoField.Year in need) year?.let { out[InfoField.Year] = it }
        return out
    }

    /**
     * Picks one value per field: the album's own songs first, then MusicBrainz for facts like the
     * year and genre, then the file name (or the file name first for title and track number).
     */
    fun combine(
        album: Map<InfoField, String>, path: Map<InfoField, String>, mb: Map<InfoField, String>,
    ): Map<InfoField, Suggested> {
        val out = LinkedHashMap<InfoField, Suggested>()
        for (field in InfoField.entries) {
            if (field == InfoField.Artwork) continue
            val order = when (field) {
                InfoField.Title, InfoField.Track -> listOf(SuggestSource.Path to path, SuggestSource.MusicBrainz to mb)
                else -> listOf(SuggestSource.Album to album, SuggestSource.MusicBrainz to mb, SuggestSource.Path to path)
            }
            order.firstNotNullOfOrNull { (src, map) -> map[field]?.let { Suggested(it, src) } }?.let { out[field] = it }
        }
        return out
    }

    // ---- 3. MusicBrainz ----

    internal class MbTrack(val disc: Int, val number: Int, val title: String, val artist: String, val lengthMs: Long)
    internal class MbRelease(
        val id: String, val title: String, val artist: String, val year: String?,
        val genre: String?, val tracks: List<MbTrack>, val hasFrontArt: Boolean,
    )

    private var lastRequest = 0L

    /** MusicBrainz asks for at most one request a second and a User-Agent that says who we are. */
    @Synchronized
    private fun mb(path: String): JSONObject {
        val wait = lastRequest + 1100 - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        lastRequest = System.currentTimeMillis()
        val conn = URL("https://musicbrainz.org/ws/2/$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "LinkedPlayer/${BuildConfig.VERSION_NAME} ( https://github.com/meeee-p/linked-player )")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode == 503) {
                Thread.sleep(2000)
                throw java.io.IOException("MusicBrainz is busy")
            }
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    private fun q(s: String) = "\"" + s.replace("\\", " ").replace("\"", " ") + "\""
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun key(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), "")

    private fun credit(o: JSONObject): String {
        val arr = o.optJSONArray("artist-credit") ?: return ""
        return (0 until arr.length()).joinToString("") { i ->
            val c = arr.getJSONObject(i)
            c.optString("name") + c.optString("joinphrase")
        }
    }

    /** Finds the release that best matches an album and returns its tracks. */
    fun findRelease(albumTitle: String, artist: String?, trackCount: Int): MbRelease? {
        var query = "release:${q(albumTitle)}"
        if (!artist.isNullOrBlank() && artist != UNKNOWN_ARTIST) query += " AND artist:${q(artist)}"
        val found = mb("release/?fmt=json&limit=15&query=" + enc(query)).optJSONArray("releases") ?: return null
        val candidates = (0 until found.length()).map { found.getJSONObject(it) }
            .filter { it.optInt("score") >= 80 && key(it.optString("title")) == key(albumTitle) }
            .ifEmpty { (0 until found.length()).map { found.getJSONObject(it) }.filter { it.optInt("score") >= 95 } }
        val best = candidates.minByOrNull { r ->
            val countPenalty = if (r.optInt("track-count") == trackCount) 0 else 10
            val official = if (r.optString("status") == "Official") 0 else 5
            val date = r.optString("date").take(4).toIntOrNull() ?: 9999
            countPenalty * 100_000 + official * 10_000 + date
        } ?: return null
        val id = best.getString("id")
        val r = mb("release/$id?fmt=json&inc=recordings+artist-credits+genres+release-groups")
        val tracks = ArrayList<MbTrack>()
        r.optJSONArray("media")?.let { media ->
            for (i in 0 until media.length()) {
                val m = media.getJSONObject(i)
                val list = m.optJSONArray("tracks") ?: continue
                for (j in 0 until list.length()) {
                    val t = list.getJSONObject(j)
                    val rec = t.optJSONObject("recording")
                    tracks += MbTrack(
                        disc = m.optInt("position", 1),
                        number = t.optString("number").toIntOrNull() ?: t.optInt("position"),
                        title = t.optString("title"),
                        artist = credit(t).ifBlank { rec?.let { credit(it) }.orEmpty() },
                        lengthMs = t.optLong("length", rec?.optLong("length") ?: 0L),
                    )
                }
            }
        }
        fun topGenre(o: JSONObject?): String? {
            val g = o?.optJSONArray("genres") ?: return null
            return (0 until g.length()).map { g.getJSONObject(it) }.maxByOrNull { it.optInt("count") }
                ?.optString("name")?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        }
        val year = (r.optString("date").ifBlank { r.optJSONObject("release-group")?.optString("first-release-date").orEmpty() })
            .take(4).takeIf { it.length == 4 }
        return MbRelease(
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
    fun findSong(title: String, artist: String?): Pair<MbRelease, MbTrack>? {
        var query = "recording:${q(title)}"
        if (!artist.isNullOrBlank() && artist != UNKNOWN_ARTIST) query += " AND artist:${q(artist)}"
        val recs = mb("recording/?fmt=json&limit=5&query=" + enc(query)).optJSONArray("recordings") ?: return null
        val rec = (0 until recs.length()).map { recs.getJSONObject(it) }
            .firstOrNull { it.optInt("score") >= 90 && key(it.optString("title")) == key(title) } ?: return null
        val releases = rec.optJSONArray("releases") ?: return null
        val rel = (0 until releases.length()).map { releases.getJSONObject(it) }
            .minByOrNull { it.optString("date").take(4).toIntOrNull() ?: 9999 } ?: return null
        val media = rel.optJSONArray("media")?.optJSONObject(0)
        val track = media?.optJSONArray("track")?.optJSONObject(0)
        val mbTrack = MbTrack(
            disc = media?.optInt("position", 1) ?: 1,
            number = track?.optString("number")?.toIntOrNull() ?: 0,
            title = rec.optString("title"),
            artist = credit(rec),
            lengthMs = rec.optLong("length"),
        )
        val release = MbRelease(
            id = rel.optString("id"), title = rel.optString("title"),
            artist = credit(rel).ifBlank { credit(rec) },
            year = rel.optString("date").take(4).takeIf { it.length == 4 },
            genre = null, tracks = listOf(mbTrack), hasFrontArt = true,
        )
        return release to mbTrack
    }

    /** Matches the album's songs to the release's tracks: by title, then track number, then length. */
    fun match(songs: List<Song>, release: MbRelease): Map<Long, MbTrack> {
        val out = HashMap<Long, MbTrack>()
        val free = release.tracks.toMutableList()
        fun take(song: Song, t: MbTrack) { out[song.id] = t; free.remove(t) }
        for (s in songs) {
            if (InfoField.Title in missing(s)) continue
            free.firstOrNull { key(it.title) == key(s.title) }?.let { take(s, it) }
        }
        for (s in songs.filter { it.id !in out && it.trackNumber > 0 }) {
            val disc = if (s.disc > 0) s.disc else 1
            free.firstOrNull { it.number == s.trackNumber && it.disc == disc }
                ?.takeIf { it.lengthMs <= 0 || s.durationMs <= 0 || kotlin.math.abs(it.lengthMs - s.durationMs) < 5000 }
                ?.let { take(s, it) }
        }
        for (s in songs.filter { it.id !in out && it.durationMs > 0 }) {
            val close = free.filter { it.lengthMs > 0 && kotlin.math.abs(it.lengthMs - s.durationMs) < 2500 }
            if (close.size == 1) take(s, close[0])
        }
        return out
    }

    /** What a matched MusicBrainz track says about a song's missing tags. */
    fun fromMusicBrainz(song: Song, release: MbRelease, track: MbTrack?): Map<InfoField, String> {
        val need = missing(song)
        val out = HashMap<InfoField, String>()
        if (track != null) {
            if (InfoField.Title in need && track.title.isNotBlank()) out[InfoField.Title] = track.title
            if (InfoField.Artist in need && track.artist.isNotBlank()) out[InfoField.Artist] = track.artist
            if (InfoField.Track in need && track.number > 0) out[InfoField.Track] = track.number.toString()
        }
        if (InfoField.Album in need && release.title.isNotBlank()) out[InfoField.Album] = release.title
        if (InfoField.AlbumArtist in need && release.artist.isNotBlank()) out[InfoField.AlbumArtist] = release.artist
        if (InfoField.Year in need) release.year?.let { out[InfoField.Year] = it }
        if (InfoField.Genre in need) release.genre?.let { out[InfoField.Genre] = it }
        return out
    }

    /** The release's front cover from the Cover Art Archive, or null. */
    fun coverArt(releaseId: String): ByteArray? = try {
        ArtSearch.download("https://coverartarchive.org/release/$releaseId/front-500")
    } catch (e: Exception) {
        null
    }
}
