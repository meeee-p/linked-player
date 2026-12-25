package com.linkedplayer.app.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.shared.DebugLog
import java.io.IOException

/** Writes down how playing goes: in the debug log, and as counts for Now Playing's quality details ([PlaybackHealth]). */
@OptIn(UnstableApi::class)
internal class PlayerLog(private val context: Context, private val player: ExoPlayer) : AnalyticsListener, Player.Listener {
    private var starting: String? = null
    private var startingAt = 0L
    private var lastState = Player.STATE_IDLE
    private var waitingSince = 0L

    init {
        player.addListener(this)
        player.addAnalyticsListener(this)
    }

    private val title: CharSequence get() = player.currentMediaItem?.mediaMetadata?.title ?: "?"

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        PlaybackHealth.reset(mediaItem?.mediaId)
        val item = mediaItem ?: return
        val from = when (item.localConfiguration?.uri?.isWeb) { true -> "streaming, ${RemoteLibrary.currentQuality(context).name}"; false -> "from a file"; null -> "?" }
        // Logged once it actually plays, with how long that took.
        starting = "\"${item.mediaMetadata.title ?: item.mediaId}\" ($from)"
        startingAt = System.currentTimeMillis()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) starting?.let {
            DebugLog.info("player", "Playing $it, started in ${System.currentTimeMillis() - startingAt} ms")
            starting = null
        }
    }

    override fun onPlayerError(error: PlaybackException) =
        DebugLog.error("player", "Couldn't play \"$title\" at ${player.currentPosition / 1000} s: ${error.errorCodeName}", error)

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = PlaybackHealth.dropout()

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        if (state == Player.STATE_BUFFERING && lastState == Player.STATE_READY && player.playWhenReady) {
            PlaybackHealth.waited()
            waitingSince = System.currentTimeMillis()
        }
        // How long the music stopped to wait for data (in the middle of a song).
        if (state == Player.STATE_READY && waitingSince > 0) {
            val seconds = (System.currentTimeMillis() - waitingSince) / 1000.0
            waitingSince = 0
            DebugLog.warn("player", "Waited ${"%.1f".format(seconds)} s for data at ${player.currentPosition / 1000} s of \"$title\"")
        }
        lastState = state
    }

    override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
        if (wasCanceled) return
        PlaybackHealth.connectionError()
        DebugLog.warn("player", "Loading \"$title\" failed (${error.message}); the player retries", error)
    }
}
