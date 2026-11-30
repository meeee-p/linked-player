package com.linkedplayer.desktop

import kotlinx.serialization.Serializable
import java.text.Normalizer

/**
 * A song: from the server (id = the server's song id) or a file in one of the PC's music folders
 * (id = "file:" + its path). Server ids are the same on every device, which is what server sync
 * uses; a PC song uses its server copy's id there (or stays on this PC only).
 */
@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String = "",
    /** The server's album id, or "file-album:<artist|album>" for the PC's own songs. */
    val albumId: String,
    val duration: Double = 0.0,
    val track: Int = 0,
    val disc: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    /** When it was added (seconds). */
    val created: Long = 0,
    val coverArt: String? = null,
    val suffix: String = "",
    val bitRate: Int = 0,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val size: Long = 0,
    /** For the PC's own songs: the file. */
    val path: String? = null,
    /** For server songs: where the file is on the server, to find it again if its id changes. */
    val serverPath: String? = null,
) {
    val isLocal: Boolean get() = id.startsWith("file:")
    /** The artist the library files it under (the album artist when there is one). */
    val libraryArtist: String get() = albumArtist.ifBlank { artist }
}

data class Album(val id: String, val title: String, val artist: String, val year: Int, val songs: List<Song>, val created: Long)

data class Artist(val name: String, val albums: List<Album>, val songs: List<Song>)

/** Songs that belong together: shuffle plays them back to back, in this order. */
@Serializable
data class LinkGroup(val id: String, val songIds: List<String>, val color: Int? = null)

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val description: String = "",
    val favorite: Boolean = false,
    val songIds: List<String> = emptyList(),
    /** Links that only apply inside this playlist (they win over library-wide ones). */
    val groups: List<LinkGroup> = emptyList(),
    /** A custom image (JPEG, base64), or null for the first song's cover. */
    val art: String? = null,
)

/** A counted play: half the song or 4 minutes (the shared countsAsPlay rule). Seconds. */
@Serializable
data class PlayRecord(val song: String, val start: Long, val length: Long)

/** A History entry, at [at] milliseconds. */
@Serializable
data class HistoryEntry(val song: String, val at: Long)

/** Everything that only exists in this app, kept the same on every device through the server. */
@Serializable
data class LibraryState(
    /** Favorite songs, newest first. */
    val favorites: List<String> = emptyList(),
    val favoriteAlbums: Set<String> = emptySet(),
    /** By name key. */
    val favoriteArtists: Set<String> = emptySet(),
    val groups: List<LinkGroup> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val plays: List<PlayRecord> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val historyClearedAt: Long = 0,
)

/** Sort key: case and a leading "The " ignored, like the other apps. */
fun nameKey(s: String): String {
    val t = s.trim().lowercase()
    return if (t.startsWith("the ") && t.length > 4) t.substring(4) else t
}

/** A name for matching across devices: "The", case, accents, spaces and punctuation ignored. */
fun matchKey(s: String): String {
    val folded = Normalizer.normalize(nameKey(s), Normalizer.Form.NFD)
    return buildString { for (c in folded) if (c.isLetterOrDigit()) append(c.lowercaseChar()) }
}

/** The letter a name files under ("The Beatles" under B, numbers under #). */
fun indexLetter(name: String): String {
    val c = Normalizer.normalize(nameKey(name), Normalizer.Form.NFD).firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: return "#"
    return if (c in 'A'..'Z') c.toString() else "#"
}

fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"
fun playCount(n: Int) = if (n == 1) "1 play" else "$n plays"

/** "3:07" or "1:02:03". */
fun formatTime(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0) return "0:00"
    val s = seconds.toInt()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** "12 songs, 48 minutes". */
fun lengthText(songs: List<Song>): String {
    val minutes = (songs.sumOf { it.duration } / 60).toInt()
    val time = if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min" else "$minutes minutes"
    return "${songCount(songs.size)}, $time"
}

/** "just now", "5 min ago", "2 hr ago", "yesterday", "3 days ago". [at] in milliseconds. */
fun agoText(at: Long): String {
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} hr ago"
        min < 48 * 60 -> "yesterday"
        else -> "${min / (24 * 60)} days ago"
    }
}

/** Streaming quality: Original sends the file as is; the others ask the server for MP3. */
enum class StreamQuality(val kbps: Int, val label: String) {
    Original(0, "Original"), High(320, "320 kbps"), Medium(192, "192 kbps"), Low(128, "128 kbps")
}
