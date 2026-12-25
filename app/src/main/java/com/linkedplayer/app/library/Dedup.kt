package com.linkedplayer.app.library

import java.text.Normalizer
import kotlin.math.abs

/**
 * Hides server songs that are also on the phone, so the library doesn't list them twice.
 * A server song counts as a copy when its title, album and artist match a phone song (ignoring
 * case, accents and punctuation) and the lengths are within a few seconds. Server songs left over
 * from an album that's also on the phone join that album, so it shows once with every track.
 */
object Dedup {
    /** Server song id -> the phone copy's id, for songs hidden as copies. Playback prefers the phone copy. */
    @Volatile var phoneCopy: Map<Long, Long> = emptyMap()
        private set

    /** The other way round: phone song id -> the hidden server copy's id (for streaming to the watch, radio). */
    @Volatile var serverCopies: Map<Long, Long> = emptyMap()
        private set

    fun serverCopyOf(phoneId: Long): Long? = serverCopies[phoneId]

    /**
     * The id a song is shown under: a hidden server copy's phone copy, or the id itself. Favorites,
     * playlists and links saved under a server id keep working once the song is also on the phone.
     */
    fun canonical(id: Long): Long = phoneCopy[id] ?: id

    /** A name for matching: "The" dropped, case, accents, spaces and punctuation ignored. */
    fun matchKey(s: String): String {
        return lettersOnly(Sorting.nameKey(s), "")
    }

    private val accents = Regex("\\p{M}+")
    private val notLetters = Regex("[^\\p{L}\\p{N}]+")

    /** [s] without accents (é is e), with everything that isn't a letter or number turned into [gap]. */
    fun lettersOnly(s: String, gap: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(accents, "").replace(notLetters, gap)

    private fun key(s: String) = matchKey(s)

    private fun artistKeys(song: Song) = setOf(key(song.artist), key(song.libraryArtist)) - ""

    /** Copies aren't hidden: no song stands for another. */
    fun showAll() {
        phoneCopy = emptyMap()
        serverCopies = emptyMap()
    }

    /** Returns the merged library and how many server songs were hidden. */
    fun merge(local: List<Song>, remote: List<Song>): Pair<List<Song>, Int> {
        if (local.isEmpty() || remote.isEmpty()) {
            showAll()
            return (local + remote) to 0
        }
        val byTitleAlbum = local.groupBy { key(it.title) + "\u0000" + key(it.album) }
        val localAlbums = HashMap<String, Long>()
        for (s in local) localAlbums.putIfAbsent(key(s.album) + "\u0000" + key(s.libraryArtist), s.albumId)

        var hidden = 0
        val copies = HashMap<Long, Long>()
        val kept = ArrayList<Song>(remote.size)
        for (r in remote) {
            val candidates = byTitleAlbum[key(r.title) + "\u0000" + key(r.album)].orEmpty()
            val rArtists = artistKeys(r)
            val copy = candidates.firstOrNull { l ->
                (artistKeys(l) intersect rArtists).isNotEmpty() &&
                    (l.durationMs <= 0 || r.durationMs <= 0 || abs(l.durationMs - r.durationMs) <= 4_000)
            }
            if (copy != null) {
                hidden++
                copies[r.id] = copy.id
                continue
            }
            val album = localAlbums[key(r.album) + "\u0000" + key(r.libraryArtist)]
            kept += if (album != null && r.album != UNKNOWN_ALBUM) r.copy(albumId = album) else r
        }
        phoneCopy = copies
        serverCopies = copies.entries.associate { (server, phone) -> phone to server }
        return (local + kept) to hidden
    }
}
