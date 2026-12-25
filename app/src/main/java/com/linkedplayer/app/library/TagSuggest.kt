package com.linkedplayer.app.library

import com.linkedplayer.app.ui.parts.Artwork
import java.util.EnumMap

/** Where a suggested tag value came from. */
internal enum class SuggestSource(val label: String) {
    Album("from the rest of the album"),
    Path("from the file name"),
    MusicBrainz("from MusicBrainz"),
}

/** The tags known for a song, from one source. */
internal typealias Tags = Map<InfoField, String>

internal data class Suggested(val value: String, val source: SuggestSource)

/**
 * Suggests values for a song's missing tags. Only missing fields get suggestions; nothing is
 * written until the user accepts them.
 */
internal object TagSuggest {
    /** The tags (not artwork) that are missing from [song]. */
    fun missing(song: Song): Set<InfoField> = MissingInfo.fields(song).toSet() - InfoField.Artwork

    // ---- 1. Other songs on the same album ----

    fun fromAlbum(song: Song, album: Album?): Tags {
        if (album == null || song.album == UNKNOWN_ALBUM || song.album.isBlank()) return emptyMap()
        val others = album.songs.filter { it.id != song.id }
        if (others.isEmpty()) return emptyMap()
        val need = missing(song)
        val out = EnumMap<InfoField, String>(InfoField::class.java)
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
    fun fromPath(song: Song): Tags {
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
        val out = EnumMap<InfoField, String>(InfoField::class.java)
        if (InfoField.Title in need && !title.isNullOrBlank() && title != song.title) out[InfoField.Title] = title
        if (InfoField.Track in need) track?.let { out[InfoField.Track] = it }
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
        album: Tags, path: Tags, mb: Tags,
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

    /** What a matched MusicBrainz track says about a song's missing tags. */
    fun fromMusicBrainz(song: Song, release: MusicBrainz.Release, track: MusicBrainz.Track?): Tags {
        val need = missing(song)
        val out = EnumMap<InfoField, String>(InfoField::class.java)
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
}
