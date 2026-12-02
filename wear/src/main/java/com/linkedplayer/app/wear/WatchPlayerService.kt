package com.linkedplayer.app.wear

import com.linkedplayer.shared.countsAsPlay

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Plays music copied to the watch, through Bluetooth headphones. Media3 holds playback (and
 * offers the headphone picker) when only the watch speaker is available, as Wear OS expects.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WatchPlayerService : MediaSessionService() {
    private var session: MediaSession? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    // The song being timed for a play (and a Last.fm scrobble, sent through the phone).
    private var trackingId: String? = null
    private var playedMs = 0L
    private var startedAtSec = 0L
    private var counted = false

    private val tick = object : Runnable {
        override fun run() {
            checkPlay()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /**
     * Counts a play once the song has played for half its length or 4 minutes (songs over 30 s),
     * the same rule as the phone app and Last.fm.
     */
    private fun checkPlay() {
        val p = session?.player ?: return
        val item = p.currentMediaItem
        if (item?.mediaId != trackingId) {
            trackingId = item?.mediaId
            playedMs = 0L
            counted = false
            startedAtSec = System.currentTimeMillis() / 1000
        }
        if (item == null || !p.isPlaying) return
        playedMs += TICK_MS
        val song = item.mediaId.toLongOrNull()?.let { WatchLibrary.snapshot(this).byId[it] } ?: return
        val length = song.durationMs.takeIf { it > 0 } ?: p.duration.takeIf { it > 0 } ?: return
        if (!counted && countsAsPlay(playedMs, length)) {
            counted = true
            Outbox.played(this, song, startedAtSec)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            // Keeps Wi-Fi awake too, for streaming with the screen off.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // No music out of the watch speaker: wait for headphones and show the picker.
            .setSuppressPlaybackOnUnsuitableOutput(true)
            // Streamed songs are kept on the watch as they play (WatchCache).
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(WatchCache.dataSourceFactory(this)))
            .build()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, WearActivity::class.java).putExtra(WearActivity.EXTRA_OPEN, "watchNow"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                // Screens send just song ids; the files and details come from the watch library.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(mediaItems.mapNotNull { itemFor(this@WatchPlayerService, it.mediaId) }.toMutableList())
            })
            .build()
        handler.post(tick)
        Companion.player = player
        // Tell the phone what's playing whenever it changes (it shows a "Playing on your watch" bar).
        player.addListener(object : androidx.media3.common.Player.Listener {
            private var starting: String? = null
            private var startingAt = 0L
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                val m = mediaItem ?: return
                val from = when (m.localConfiguration?.uri?.scheme) { "http", "https" -> "streaming"; else -> "copied to the watch" }
                starting = "\"${m.mediaMetadata.title ?: m.mediaId}\" ($from)"
                startingAt = System.currentTimeMillis()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) starting?.let {
                    com.linkedplayer.shared.DebugLog.info("player", "Playing $it, started in ${System.currentTimeMillis() - startingAt} ms")
                    starting = null
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val title = player.currentMediaItem?.mediaMetadata?.title ?: player.currentMediaItem?.mediaId ?: "?"
                com.linkedplayer.shared.DebugLog.error("player", "Couldn't play \"$title\" at ${player.currentPosition / 1000} s: ${error.errorCodeName}", error)
            }

            override fun onEvents(p: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                if (events.containsAny(
                        androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION,
                        androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED,
                        androidx.media3.common.Player.EVENT_TIMELINE_CHANGED,
                        androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY,
                    )
                ) reportSoon()
            }
        })
    }

    private val report = Runnable {
        PhoneReport.push(this, PhoneReport.state(this, session?.player))
        TileState.update(this, session?.player)
    }

    /** Waits a moment so a burst of changes (skip + start) becomes one message. */
    private fun reportSoon() {
        handler.removeCallbacks(report)
        handler.postDelayed(report, 400)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(report)
        Companion.player = null
        // The phone hides its watch bar.
        PhoneReport.push(this, org.json.JSONObject().put("has", false))
        TileState.update(this, null)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private const val TICK_MS = 1000L

        /** The watch player while the service runs (main thread), for the phone's controls. */
        var player: androidx.media3.common.Player? = null
            private set

        /** A playable item for a song on the watch, or null if its file isn't here. */
        fun itemFor(context: Context, mediaId: String): MediaItem? {
            val id = mediaId.toLongOrNull() ?: return null
            val lib = WatchLibrary.snapshot(context)
            val song = lib.byId[id] ?: return null
            val art = WatchLibrary.artFile(context, song.albumId)
            // A copied song plays from its file; anything else streams from the server (MP3 320).
            val server = lib.server
            val uri = when {
                song.local -> WatchLibrary.uriFor(context, song)
                server != null && song.sid != null -> Uri.parse(server.streamUrl(song.sid))
                else -> return null
            }
            val artUri = when {
                art.exists() -> Uri.fromFile(art)
                server != null && song.coverArt != null -> Uri.parse(server.coverUrl(song.coverArt))
                else -> null
            }
            return MediaItem.Builder()
                .setMediaId(mediaId)
                .setUri(uri)
                .apply { if (!song.local && song.sid != null) setCustomCacheKey(WatchCache.keyFor(song.sid)) }
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.artist)
                        .setAlbumTitle(song.album)
                        .setArtworkUri(artUri)
                        .setDurationMs(song.durationMs.takeIf { it > 0 })
                        .build()
                )
                .build()
        }
    }
}
