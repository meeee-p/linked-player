package com.linkedplayer.app.state

import android.app.Application
import androidx.media3.session.MediaController
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.LinkedShuffle
import com.linkedplayer.app.library.Song
import com.linkedplayer.app.library.Sorting
import com.linkedplayer.app.playList
import com.linkedplayer.app.server.RemoteLibrary

/**
 * Plays a radio built from [seed]: songs like it from your server (Navidrome's similar-songs
 * lookup), or, if that has nothing (phone-only song, no connection), songs by the same artist
 * and in the same genre. Linked groups are always added whole and in order.
 */
fun AppViewModel.startRadio(controller: MediaController?, seed: Song) {
    val app = getApplication<Application>()
    showSnack("Starting radio from \"${seed.title}\"…")
    background({
        val onServer = if (RemoteLibrary.isRemote(seed.id)) seed.id else Dedup.serverCopyOf(seed.id)
        onServer?.let { RemoteLibrary.track(app, it) }?.let { RemoteLibrary.server(app)?.similarSongs(it.serverId) }.orEmpty().map(RemoteLibrary::songIdFor)
    }) { similar ->
        // (A server song may be shown as its phone copy.)
        val found = similar.getOrDefault(emptyList()).mapNotNull(::songById).distinct()
        val fromServer = found.size >= 5
        val picks = if (fromServer) found else likeIt(seed)
        val queue = (listOf(seed) + picks.filter { it.id != seed.id }).flatMap { withGroup(it) }.distinct()
        if (queue.size <= 1) {
            showSnack("Not enough similar music for a radio from this song")
        } else {
            controller?.playList(queue)
            showSnack(if (fromServer) "Radio: songs like \"${seed.title}\"" else "Radio: more from ${seed.artist} and similar")
        }
    }
}

/** Radio without the server: the same artist and genre, spread out by smart shuffle. */
private fun AppViewModel.likeIt(seed: Song): List<Song> {
    val artist = Sorting.nameKey(seed.libraryArtist)
    val pool = songs.filter { s ->
        s.id != seed.id && (Sorting.nameKey(s.libraryArtist) == artist || (seed.genre.isNotBlank() && s.genre.equals(seed.genre, ignoreCase = true)))
    }
    return LinkedShuffle.shuffle(pool, lists.groups, smart = true).take(60)
}
