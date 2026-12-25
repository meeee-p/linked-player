package com.linkedplayer.app.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.linkedplayer.app.library.UNKNOWN_ARTIST
import com.linkedplayer.app.stats.LastFm
import com.linkedplayer.app.stats.PlayHistory
import com.linkedplayer.app.stats.PlayStats
import com.linkedplayer.app.stats.ScrobbleTiming
import com.linkedplayer.app.stats.ScrobbleTrack
import com.linkedplayer.shared.countsAsPlay
import java.util.concurrent.Executors

/** What listening leaves behind: History, play counts and Last.fm scrobbles, for the song that's playing. Main thread. */
internal class PlayTracker(private val context: Context, private val player: Player) : Player.Listener {
    private val lastFm = LastFm(context)
    /** Saving and sending, one after the other. */
    private val work = Executors.newSingleThreadExecutor()

    private var songId: String? = null
    private var startedAtSec = 0L
    private var playedMs = 0L
    private var inHistory = false
    private var counted = false
    private var announced = false
    private var scrobbled = false

    init {
        player.addListener(this)
        work.execute { lastFm.flush() }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = start(mediaItem)

    fun close() {
        PlayHistory.leaveCurrent()
        work.shutdown()
    }

    /** [item] starts (again). */
    private fun start(item: MediaItem?) {
        PlayHistory.leaveCurrent()
        songId = item?.mediaId
        startedAtSec = System.currentTimeMillis() / 1000
        playedMs = 0L
        inHistory = false
        counted = false
        announced = false
        scrobbled = false
    }

    /** [item] played for another [ms] (on the phone, or the device it's cast to). */
    fun played(item: MediaItem, ms: Long) {
        if (item.mediaId != songId) start(item)
        playedMs += ms
        val id = item.mediaId.toLongOrNull()
        // History: anything played for 10 seconds.
        if (!inHistory && playedMs >= 10_000L) {
            inHistory = true
            id?.let { PlayHistory.add(context, it) }
        }
        // A "play" counts once the song has played half its length or 4 minutes (the Last.fm rule).
        val length = lengthMs(item)
        val started = startedAtSec
        if (!counted && length != null && countsAsPlay(playedMs, length)) {
            counted = true
            if (id != null) work.execute { PlayStats.recordPlay(context, id, started, length / 1000) }
        }

        if (!lastFm.isLoggedIn) return
        val track = trackOf(item, length) ?: return
        if (!announced) {
            announced = true
            work.execute { lastFm.updateNowPlaying(track) }
        }
        // The owner's scrobble rule (Settings → Last.fm); by default the same as a play.
        if (!scrobbled && length != null && ScrobbleTiming.counts(context, playedMs, length)) {
            scrobbled = true
            work.execute {
                lastFm.queueScrobble(track)
                lastFm.flush()
            }
        }
    }

    /** The song's length: from the player, or from the library when a stream doesn't say. */
    private fun lengthMs(item: MediaItem): Long? =
        player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item.mediaMetadata.durationMs?.takeIf { it > 0 }

    private fun trackOf(item: MediaItem, lengthMs: Long?): ScrobbleTrack? {
        val about = item.mediaMetadata
        val artist = about.artist?.toString().orEmpty()
        val title = about.title?.toString().orEmpty()
        if (artist.isBlank() || artist == UNKNOWN_ARTIST || title.isBlank()) return null
        return ScrobbleTrack(artist, title, about.albumTitle?.toString().orEmpty(), (lengthMs ?: 0L) / 1000, startedAtSec)
    }
}
