package com.linkedplayer.app.library

import android.os.Build
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.server.Downloads
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.app.ui.parts.Artwork

/** Where a song plays from. */
enum class SongSource(val label: String) {
    Device("On this phone"),
    Downloaded("Downloaded"),
    Streaming("Streaming"),
}

/** Songs in the library, filtered by where they're kept. */
enum class SourceFilter(val label: String) {
    All("Everything"),
    Saved("Saved on this phone"),
    Streaming("Streaming only");

    fun matches(song: Song): Boolean = when (this) {
        All -> true
        Saved -> song.source() != SongSource.Streaming
        Streaming -> song.source() == SongSource.Streaming
    }
}

fun Song.source(): SongSource = when {
    !RemoteLibrary.isRemote(id) -> SongSource.Device
    Downloads.states[id] == Downloads.State.Done -> SongSource.Downloaded
    else -> SongSource.Streaming
}

/** A tag a song can be missing. [important] ones get a warning mark in song lists. */
enum class InfoField(val label: String, val important: Boolean) {
    Title("Title", true),
    Artist("Artist", true),
    Album("Album", true),
    AlbumArtist("Album artist", false),
    Year("Year", false),
    Track("Track number", false),
    Genre("Genre", false),
    Artwork("Artwork", false),
}

object MissingInfo {
    /** Android 10 and older don't report genre for files on the phone, so it can't be checked there. */
    private fun canCheckGenre(song: Song) = RemoteLibrary.isRemote(song.id) || Build.VERSION.SDK_INT >= 30

    /** Tags missing from [song]. Artwork is checked separately, since it needs loading. */
    fun fields(song: Song): List<InfoField> = buildList {
        if (titleMissing(song)) add(InfoField.Title)
        if (song.artist.isBlank() || song.artist == UNKNOWN_ARTIST) add(InfoField.Artist)
        if (song.album.isBlank() || song.album == UNKNOWN_ALBUM) add(InfoField.Album)
        if (song.albumArtist.isBlank() && !RemoteLibrary.isRemote(song.id)) add(InfoField.AlbumArtist)
        if (song.year <= 0) add(InfoField.Year)
        if (song.trackNumber <= 0) add(InfoField.Track)
        if (song.genre.isBlank() && canCheckGenre(song)) add(InfoField.Genre)
    }

    fun hasImportantGaps(song: Song): Boolean =
        titleMissing(song) || song.artist.isBlank() || song.artist == UNKNOWN_ARTIST ||
            song.album.isBlank() || song.album == UNKNOWN_ALBUM

    /** No title tag: Android then uses the file name instead, so a title equal to the file name means it's missing. */
    private fun titleMissing(song: Song): Boolean {
        if (song.title.isBlank() || song.title == "Unknown title") return true
        val name = song.path?.substringAfterLast('/')?.substringBeforeLast('.') ?: return false
        return name.isNotBlank() && name.equals(song.title.trim(), ignoreCase = true)
    }
}
