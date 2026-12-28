package com.linkedplayer.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.MoreExecutors
import com.linkedplayer.app.player.ABLoop
import com.linkedplayer.app.player.AutoLibrary
import com.linkedplayer.app.player.Cast
import com.linkedplayer.app.player.EqEngine
import com.linkedplayer.app.player.EqSettings
import com.linkedplayer.app.player.OutputDevice
import com.linkedplayer.app.player.PlayTracker
import com.linkedplayer.app.player.PlayerLog
import com.linkedplayer.app.player.PlayerVolume
import com.linkedplayer.app.player.Preloader
import com.linkedplayer.app.player.QueueKeeper
import com.linkedplayer.app.player.QueueOrderKeeper
import com.linkedplayer.app.player.SessionCallback
import com.linkedplayer.app.player.SessionPlayer
import com.linkedplayer.app.player.SleepTimer
import com.linkedplayer.app.player.SongSources
import com.linkedplayer.app.player.StreamCache
import com.linkedplayer.app.server.RemoteLibrary
import java.util.concurrent.Executors

/**
 * Plays music in the background, with the standard media notification and lock-screen controls. This
 * sets the player up and keeps it going; what it plays, counts, saves and logs are the parts below.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private val handler = Handler(Looper.getMainLooper())
    /** Looking things up in the library: for Android Auto, and for the saved queue. */
    private val work = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private val sources = SongSources(this)
    private val eq = EqEngine()

    private lateinit var player: ExoPlayer
    /** What the session sees: the phone's player, or a DLNA device while casting. */
    private lateinit var shown: SessionPlayer
    private lateinit var session: MediaLibrarySession
    private lateinit var volume: PlayerVolume
    private lateinit var tracker: PlayTracker
    private lateinit var queue: QueueKeeper
    private lateinit var preloader: Preloader
    private var outputWatch: AudioDeviceCallback? = null

    override fun onCreate() {
        super.onCreate()
        val library = AutoLibrary(this)
        player = makePlayer()
        shown = SessionPlayer(this, player, sources::forCasting)
        Cast.player = shown
        volume = PlayerVolume(this, player)
        PlayerLog(this, player)
        tracker = PlayTracker(this, shown)
        queue = QueueKeeper(this, shown, library::song, sources)
        QueueOrderKeeper(shown, events = player)
        preloader = Preloader(this, player)
        player.addListener(sleepAndSound)
        shown.addListener(widget)

        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, shown, SessionCallback(library, sources, queue, work)).setSessionActivity(openApp).build()

        EqSettings.load(this)
        EqSettings.onChange = { handler.post { eq.apply() } }
        // Each pair of headphones (or DAC, or the speaker) can keep its own equalizer.
        outputWatch = OutputDevice.watch(this, handler) { key, name -> EqSettings.switchDevice(this, key, name) }
        eq.attach(player.audioSessionId)

        queue.restore(work)
        handler.post(everySecond)
        handler.post(loopCheck)
    }

    private fun makePlayer(): ExoPlayer {
        val music = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        // Converted MP3 streams have no length header; estimate it from the bitrate.
        val formats = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).setConstantBitrateSeekingAlwaysEnabled(true)
        return ExoPlayer.Builder(this)
            .setAudioAttributes(music, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // Keep the CPU and Wi-Fi awake while playing, so streaming with the screen off isn't
            // starved by power saving (Media3's advice for streaming apps).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Streamed songs go through the on-phone cache, with a deep buffer.
            .setMediaSourceFactory(DefaultMediaSourceFactory(StreamCache.dataSourceFactory(this), formats))
            .setLoadControl(StreamCache.loadControl(RemoteLibrary.wholeSong(this)))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        queue.save()
        if (!shown.playWhenReady || shown.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        queue.save()
        outputWatch?.let { getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(it) }
        EqSettings.onChange = null
        eq.release()
        tracker.close()
        volume.close()
        preloader.release()
        ABLoop.clear()
        SleepTimer.cancel()
        if (Cast.player === shown) Cast.player = null
        Cast.active = null
        shown.release()
        session.release()
        work.shutdown()
        super.onDestroy()
    }

    // ---- What happens while it plays ----

    private val everySecond = object : Runnable {
        private var seconds = 0

        override fun run() {
            runSleepTimer()
            // (Songs on a DLNA device count too.)
            if (shown.isPlaying) {
                player.currentMediaItem?.let { tracker.played(it, 1000) }
                if (++seconds % 5 == 0) queue.save()
            }
            handler.postDelayed(this, 1000)
        }
    }

    /** Jumps back to the loop start whenever an A–B loop reaches its end. */
    private val loopCheck = object : Runnable {
        override fun run() {
            val start = ABLoop.startMs
            val end = ABLoop.endMs
            if (start != null && end != null) {
                if (player.currentMediaItem?.mediaId != ABLoop.mediaId) ABLoop.clear()
                else if (shown.currentPosition >= end) shown.seekTo(start)
            }
            handler.postDelayed(this, if (ABLoop.active) 40L else 400L)
        }
    }

    private fun runSleepTimer() {
        val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it).mediaId.toLongOrNull() }
        player.pauseAtEndOfMediaItems = SleepTimer.stopsAfter(player.currentMediaItem?.mediaId?.toLongOrNull(), next)
        val left = SleepTimer.remainingMs()
        if (left == 0L) {
            shown.pause()
            SleepTimer.cancel()
        }
        // Fades out over the last 10 seconds.
        volume.fade = if (left == null || left == 0L) 1f else (left / 10_000f).coerceAtMost(1f)
    }

    private val sleepAndSound = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) = eq.attach(audioSessionId)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // "End of song" sleep timer: the player paused itself at the end of the song.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && (SleepTimer.endOfSong || SleepTimer.endOfGroup != null)) {
                SleepTimer.cancel()
                player.pauseAtEndOfMediaItems = false
            }
        }
    }

    /** Keeps the home-screen widget up to date (also while casting: [shown] reports that). */
    private val widget = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) return
            val item = player.currentMediaItem
            NowPlayingWidget.update(
                this@PlaybackService, item?.mediaId?.toLongOrNull(), item?.mediaMetadata?.title?.toString(), item?.mediaMetadata?.artist?.toString(),
                player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING),
            )
        }
    }

    // ---- Started by a media button ----

    /**
     * A play/pause press from headphones, the car or the widget starts this service with
     * startForegroundService, and Android then insists on a notification within a few seconds.
     * Media3 only shows one once something plays, so a press that plays nothing (a pause with
     * nothing playing, or no saved queue to resume) crashed the app (2.2 on Android 17). So the
     * notification goes up straight away, in the same slot Media3's own one uses (it replaces it),
     * and is taken down again a little later if nothing ended up playing.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
            runCatching { startForegroundNow() }
            handler.removeCallbacks(settleForeground)
            handler.postDelayed(settleForeground, 4_000)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun startForegroundNow() {
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(channel) == null) {
            manager.createNotificationChannel(NotificationChannel(channel, "Now playing", NotificationManager.IMPORTANCE_LOW))
        }
        val note = NotificationCompat.Builder(this, channel)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle("Linked Player").setContentText("Starting…").setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, note, type)
    }

    /** After a media-button start: if nothing is playing, drop the foreground state again. */
    private val settleForeground = Runnable {
        val queued = shown.mediaItemCount > 0
        if (shown.isPlaying || (shown.playWhenReady && queued)) return@Runnable
        // With a queue, Media3 keeps its paused notification; without one, take ours away.
        runCatching { ServiceCompat.stopForeground(this, if (queued) ServiceCompat.STOP_FOREGROUND_DETACH else ServiceCompat.STOP_FOREGROUND_REMOVE) }
    }
}
