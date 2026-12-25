package com.linkedplayer.app.server

import android.content.Context
import androidx.core.content.edit
import com.linkedplayer.app.library.Album
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.UNKNOWN_ALBUM
import com.linkedplayer.app.library.UNKNOWN_ARTIST

/**
 * Builds download file names from a song's tags with a template such as
 * `{albumartist}/{album}/[{disc}-]{track} {title}`.
 *
 * - `/` starts a new folder.
 * - Parts in `[ ]` are left out when any tag inside them is empty, e.g. `[{disc}-]` for single-disc albums.
 * - The file extension is added automatically, and everything goes under Music/Linked Player.
 */
object DownloadNames {
    const val DEFAULT = "{albumartist}/{album}/[{disc}-]{track} {title}"

    val presets = listOf(
        "Artist / Album / 01 Title" to "{albumartist}/{album}/{track} {title}",
        "Artist / Album / 1-01 Title" to DEFAULT,
        "Artist / Year - Album / 01 Title" to "{albumartist}/[{year} - ]{album}/[{disc}-]{track} {title}",
        "Artist / Album / 01 - Artist - Title" to "{albumartist}/{album}/[{disc}-]{track} - {artist} - {title}",
        "Genre / Artist / Album / 01 Title" to "{genre}/{albumartist}/{album}/[{disc}-]{track} {title}",
        "Artist - Title (one folder)" to "{artist} - {title}",
    )

    val tokens = listOf(
        "{title}" to "Title",
        "{artist}" to "Artist",
        "{albumartist}" to "Album artist (or artist)",
        "{album}" to "Album",
        "{track}" to "Track number, two digits",
        "{disc}" to "Disc number",
        "{year}" to "Year",
        "{genre}" to "Genre",
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    fun template(context: Context): String = prefs(context).getString("nameTemplate", null) ?: DEFAULT

    fun setTemplate(context: Context, template: String) {
        prefs(context).edit { putString("nameTemplate", template.trim().ifBlank { DEFAULT }) }
    }

    /** Characters Android doesn't allow in file names. */
    fun safe(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().trimEnd('.').take(80)

    private fun values(song: Song, multiDisc: Boolean): Map<String, String> = mapOf(
        "title" to song.title,
        "artist" to song.artist.takeUnless { it == UNKNOWN_ARTIST }.orEmpty(),
        "albumartist" to song.libraryArtist.takeUnless { it == UNKNOWN_ARTIST }.orEmpty(),
        "album" to song.album.takeUnless { it == UNKNOWN_ALBUM }.orEmpty(),
        "track" to (if (song.trackNumber > 0) "%02d".format(song.trackNumber) else ""),
        // Only albums with more than one disc get a disc number, so single-disc albums don't all say "1-".
        "disc" to (if (multiDisc && song.disc > 0) song.disc.toString() else ""),
        "year" to (if (song.year > 0) song.year.toString() else ""),
        "genre" to song.genre,
    ).mapValues { safe(it.value) }

    private val token = Regex("""\{(\w+)\}""")

    /** The path for [song] under Music/Linked Player, without the extension, e.g. `Radiohead/OK Computer/1-03 Subterranean`. */
    fun build(song: Song, template: String, multiDisc: Boolean = song.disc > 1): String {
        val v = values(song, multiDisc)
        fun fill(text: String) = token.replace(text) { m -> v[m.groupValues[1].lowercase()] ?: m.value }
        // Optional parts: dropped when any tag inside them is empty.
        val withOptional = Regex("""\[([^\[\]]*)\]""").replace(template) { m ->
            val inner = m.groupValues[1]
            val empty = token.findAll(inner).any { v[it.groupValues[1].lowercase()].isNullOrEmpty() }
            if (empty) "" else inner
        }
        val parts = withOptional.split('/').map { part ->
            fill(part).replace(Regex("""\s+"""), " ")
                .trim().trim('-', '_', '.', ' ').trim()
        }
        // A folder whose tags are all empty becomes "Unknown" rather than vanishing.
        val folders = parts.dropLast(1).filterIndexed { i, _ -> withOptional.split('/')[i].isNotBlank() }.map { it.ifBlank { "Unknown" } }
        val file = parts.lastOrNull()?.takeIf { it.isNotBlank() } ?: safe(song.title).ifBlank { "Unknown" }
        return (folders + file).joinToString("/")
    }

    /** A song to show in the preview when the library has none from the server. */
    val sample = Song(
        id = -1, title = "Subterranean Homesick Alien", artist = "Radiohead", album = "OK Computer",
        durationMs = 0, albumArtist = "Radiohead", year = 1997, track = 1003, genre = "Alternative",
    )
}
