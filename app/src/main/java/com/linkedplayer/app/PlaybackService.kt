package com.linkedplayer.app

import com.linkedplayer.shared.countsAsPlay

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.linkedplayer.shared.VolumeLeveling
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Plays music in the background (with the standard media notification and lock-screen controls),
 * handles Last.fm scrobbling, and lets Android Auto browse and play the library.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private lateinit var library: AutoLibrary
    private val browseIo = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private lateinit var player: ExoPlayer
    /** What the session sees: the phone's player, or a DLNA device while casting. */
    private lateinit var sessionPlayer: SessionPlayer
    private lateinit var lastFm: LastFm
    private lateinit var io: ExecutorService
    private val handler = Handler(Looper.getMainLooper())
    private var outputWatch: android.media.AudioDeviceCallback? = null
    private var startingSong: String? = null
    private var startingAt = 0L
    private val eq = EqEngine()
    private lateinit var preloader: Preloader

    /** Volume from leveling; the sleep timer fades out from here. */
    private var levelVolume = 1f

    // Scrobble tracking for the current song
    private var trackingId: String? = null
    private var playedMs = 0L
    private var startedAtSec = 0L
    private var scrobbled = false
    private var nowPlayingSent = false
    private var counted = false
    private var inHistory = false

    private val tick = object : Runnable {
        override fun run() {
            onTick()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Smooth volume from the Now Playing bar (called on the main thread).
        FineVolume.onChange = { if (::player.isInitialized && !fading) player.volume = levelVolume * FineVolume.factor }
        // Volume leveling changed in Settings: the playing song follows at once.
        getSharedPreferences("settings", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(levelingListener)
        lastFm = LastFm(this)
        io = Executors.newSingleThreadExecutor()

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            // Keep the CPU and Wi-Fi awake while playing, so streaming with the screen off isn't
            // starved by power saving (Media3's advice for streaming apps).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Streamed songs go through the on-phone cache, with a deep buffer.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    StreamCache.dataSourceFactory(this),
                    // Converted MP3 streams have no length header; estimate it from the bitrate.
                    DefaultExtractorsFactory()
                        .setConstantBitrateSeekingEnabled(true)
                        .setConstantBitrateSeekingAlwaysEnabled(true)
                )
            )
            .setLoadControl(StreamCache.loadControl(RemoteLibrary.wholeSong(this)))
            .build()
        preloader = Preloader(this)

        // Counts glitches per song for the quality details (see PlaybackHealth).
        player.addAnalyticsListener(object : AnalyticsListener {
            private var lastState = Player.STATE_IDLE
            private var waitingSince = 0L

            override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                PlaybackHealth.dropout()
            }

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                if (state == Player.STATE_BUFFERING && lastState == Player.STATE_READY && player.playWhenReady) {
                    PlaybackHealth.waited()
                    waitingSince = System.currentTimeMillis()
                }
                // How long the music stopped to wait for data (in the middle of a song).
                if (state == Player.STATE_READY && waitingSince > 0) {
                    val ms = System.currentTimeMillis() - waitingSince
                    waitingSince = 0
                    com.linkedplayer.shared.DebugLog.warn("player", "Waited ${"%.1f".format(ms / 1000.0)} s for data at ${player.currentPosition / 1000} s of \"${player.currentMediaItem?.mediaMetadata?.title ?: "?"}\"")
                }
                lastState = state
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                if (!wasCanceled) {
                    PlaybackHealth.connectionError()
                    val title = player.currentMediaItem?.mediaMetadata?.title ?: "?"
                    com.linkedplayer.shared.DebugLog.warn("player", "Loading \"$title\" failed (${error.message}); the player retries", error)
                }
            }
        })

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                PlaybackHealth.reset(mediaItem?.mediaId)
                mediaItem?.let { m ->
                    val from = when (m.localConfiguration?.uri?.scheme) { "http", "https" -> "streaming, ${RemoteLibrary.currentQuality(this@PlaybackService).name}"; null -> "?"; else -> "from a file" }
                    // Logged once it actually plays, with how long that took.
                    startingSong = "\"${m.mediaMetadata.title ?: m.mediaId}\" ($from)"
                    startingAt = System.currentTimeMillis()
                }
                startTracking(mediaItem)
                preloadUpcoming()
                saveQueue()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                preloadUpcoming()
                if (restored) queueChanged = true
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) startingSong?.let {
                    com.linkedplayer.shared.DebugLog.info("player", "Playing $it, started in ${System.currentTimeMillis() - startingAt} ms")
                    startingSong = null
                }
                // Paused or stopped: remember exactly where.
                if (!isPlaying) saveQueue()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val title = player.currentMediaItem?.mediaMetadata?.title ?: "?"
                com.linkedplayer.shared.DebugLog.error("player", "Couldn't play \"$title\" at ${player.currentPosition / 1000} s: ${error.errorCodeName}", error)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                preloadUpcoming()
            }

            override fun onTracksChanged(tracks: Tracks) {
                applyLeveling(tracks)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                eq.attach(audioSessionId)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // "End of song" sleep timer: the player paused itself at the end of the song.
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && (SleepTimer.endOfSong || SleepTimer.endOfGroup != null)) {
                    SleepTimer.cancel()
                    player.pauseAtEndOfMediaItems = false
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        library = AutoLibrary(this)
        sessionPlayer = SessionPlayer(this, player) { id -> castSource(id) }
        Cast.player = sessionPlayer
        // Keep the home-screen widget up to date (also while casting: the session player reports that).
        sessionPlayer.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    val item = p.currentMediaItem
                    NowPlayingWidget.update(
                        this@PlaybackService, item?.mediaId?.toLongOrNull(),
                        item?.mediaMetadata?.title?.toString(), item?.mediaMetadata?.artist?.toString(),
                        p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING),
                    )
                }
            }
        })
        session = MediaLibrarySession.Builder(this, sessionPlayer, SessionCallback())
            .setSessionActivity(openApp)
            .build()

        handler.post(tick)
        restoreQueue()
        handler.post(loopCheck)

        EqSettings.load(this)
        EqSettings.onChange = { handler.post { eq.apply() } }
        // Each pair of headphones (or DAC, or the speaker) can keep its own equalizer.
        outputWatch = OutputDevice.watch(this, handler) { key, name -> EqSettings.switchDevice(this, key, name) }
        eq.attach(player.audioSessionId)
        io.execute { lastFm.flush() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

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
        val manager = getSystemService(android.app.NotificationManager::class.java)
        val channel = androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        if (android.os.Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(channel) == null) {
            manager.createNotificationChannel(
                android.app.NotificationChannel(channel, "Now playing", android.app.NotificationManager.IMPORTANCE_LOW)
            )
        }
        val note = androidx.core.app.NotificationCompat.Builder(this, channel)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle("Linked Player")
            .setContentText("Starting…")
            .setSilent(true)
            .build()
        androidx.core.app.ServiceCompat.startForeground(
            this,
            androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            note,
            if (android.os.Build.VERSION.SDK_INT >= 29) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
    }

    /** After a media-button start: if nothing is playing, drop the foreground state again. */
    private val settleForeground = Runnable {
        val p = sessionPlayer
        if (p.isPlaying || (p.playWhenReady && p.mediaItemCount > 0)) return@Runnable
        // With a queue, Media3 keeps its paused notification; without one, take ours away.
        val how = if (p.mediaItemCount > 0) androidx.core.app.ServiceCompat.STOP_FOREGROUND_DETACH
            else androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE
        runCatching { androidx.core.app.ServiceCompat.stopForeground(this, how) }
    }


    override fun onTaskRemoved(rootIntent: Intent?) {
        saveQueue()
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        outputWatch?.let { getSystemService(android.media.AudioManager::class.java)?.unregisterAudioDeviceCallback(it) }
        handler.removeCallbacks(settleForeground)
        saveQueue()
        PlayHistory.leaveCurrent()
        FineVolume.onChange = null
        getSharedPreferences("settings", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(levelingListener)
        if (Cast.player === sessionPlayer) Cast.player = null
        Cast.active = null
        browseIo.shutdown()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(loopCheck)
        ABLoop.clear()
        SleepTimer.cancel()
        EqSettings.onChange = null
        eq.release()
        preloader.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        io.shutdown()
        super.onDestroy()
    }

    // ---- Scrobbling ----

    /** Jumps back to the loop start whenever an A–B loop reaches its end. */
    private val loopCheck = object : Runnable {
        override fun run() {
            val start = ABLoop.startMs
            val end = ABLoop.endMs
            if (start != null && end != null) {
                if (player.currentMediaItem?.mediaId != ABLoop.mediaId) ABLoop.clear()
                else if (sessionPlayer.currentPosition >= end) sessionPlayer.seekTo(start)
            }
            handler.postDelayed(this, if (ABLoop.active) 40L else 400L)
        }
    }

    private fun startTracking(item: MediaItem?) {
        trackingId = item?.mediaId
        PlayHistory.leaveCurrent()
        playedMs = 0L
        scrobbled = false
        counted = false
        inHistory = false
        nowPlayingSent = false
        startedAtSec = System.currentTimeMillis() / 1000
    }

    private fun onTick() {
        runSleepTimer()
        val item = player.currentMediaItem ?: return
        if (item.mediaId != trackingId) startTracking(item)
        // Counts plays on a DLNA device too (scrobbles, history, play counts).
        if (!sessionPlayer.isPlaying) return

        playedMs += TICK_MS
        if (playedMs % 5_000L == 0L) saveQueue()

        // History: anything played for 10 seconds.
        if (!inHistory && playedMs >= 10_000L) {
            inHistory = true
            item.mediaId.toLongOrNull()?.let { PlayHistory.add(this, it) }
        }

        // A "play" counts once the song has played half its length or 4 minutes (the Last.fm rule).
        val total = lengthMs()
        val qualifies = total != C.TIME_UNSET && countsAsPlay(playedMs, total)
        if (qualifies && !counted) {
            counted = true
            val id = item.mediaId.toLongOrNull()
            val started = startedAtSec
            if (id != null) io.execute { PlayStats.recordPlay(this, id, started, total / 1000) }
        }

        if (!lastFm.isLoggedIn) return

        val track = trackFor(item) ?: return

        if (!nowPlayingSent) {
            nowPlayingSent = true
            io.execute { lastFm.updateNowPlaying(track) }
        }

        // The owner's scrobble rule (Settings → Last.fm); by default the same as a play.
        if (!scrobbled && total != C.TIME_UNSET && ScrobbleTiming.counts(this, playedMs, total)) {
            scrobbled = true
            io.execute {
                lastFm.queueScrobble(track)
                lastFm.flush()
            }
        }
    }

    private fun trackFor(item: MediaItem): ScrobbleTrack? {
        val md = item.mediaMetadata
        val artist = md.artist?.toString()
        val title = md.title?.toString()
        if (artist.isNullOrBlank() || artist == UNKNOWN_ARTIST || title.isNullOrBlank()) return null
        val duration = lengthMs()
        return ScrobbleTrack(
            artist = artist,
            track = title,
            album = md.albumTitle?.toString().orEmpty(),
            durationSec = if (duration == C.TIME_UNSET) 0 else duration / 1000,
            timestamp = startedAtSec,
        )
    }

    // ---- Load-ahead for streamed songs ----

    /** Downloads the next few streamed songs in the queue into the cache, so they start instantly. */
    private fun preloadUpcoming() {
        val count = player.mediaItemCount
        val ahead = RemoteLibrary.preloadCount(this)
        if (count == 0 || ahead <= 0) return
        val current = player.currentMediaItemIndex
        val upcoming = ArrayList<MediaItem>()
        for (step in 1..ahead) {
            var index = current + step
            if (index >= count) {
                if (player.repeatMode == Player.REPEAT_MODE_ALL) index %= count else break
            }
            if (index == current) break
            upcoming.add(player.getMediaItemAt(index))
        }
        preloader.preload(upcoming)
    }

    // ---- Sleep timer ----

    private var fading = false

    private fun runSleepTimer() {
        player.pauseAtEndOfMediaItems = SleepTimer.endOfSong || (SleepTimer.endOfGroup != null && run {
            val next = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it).mediaId.toLongOrNull() }
            SleepTimer.stopsAfter(player.currentMediaItem?.mediaId?.toLongOrNull(), next)
        })
        val left = SleepTimer.remainingMs()
        if (left == null || left >= 10_000L) {
            // No timer, or not near the end yet (also undoes a fade if the timer was cancelled).
            if (fading) {
                player.volume = levelVolume * FineVolume.factor
                fading = false
            }
            return
        }
        if (left <= 0L) {
            sessionPlayer.pause()
            SleepTimer.cancel()
            player.volume = levelVolume * FineVolume.factor
            fading = false
        } else {
            fading = true
            player.volume = levelVolume * FineVolume.factor * (left / 10_000f) // fade out over the last 10 seconds
        }
    }

    // ---- Volume leveling ----

    /**
     * Sets the player volume from the song's ReplayGain tags (read by the player from MP3, FLAC,
     * Ogg/Opus and M4A metadata), else the server's numbers for it (a converted stream loses its
     * tags, and a phone file may have none while its server copy does), else the app's own loudness
     * scan. Songs with none of these play at full volume. The rule itself is `VolumeLeveling` (:core).
     */
    // Kept in a field: SharedPreferences holds its listeners weakly.
    private val levelingListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "leveling" && ::player.isInitialized && !fading) applyLeveling(player.currentTracks)
    }

    private fun applyLeveling(tracks: Tracks) {
        val mode = getSharedPreferences("settings", MODE_PRIVATE).getString("leveling", Leveling.Off.name) ?: Leveling.Off.name
        if (mode == Leveling.Off.name) {
            levelVolume = 1f
            player.volume = levelVolume * FineVolume.factor
            return
        }
        var trackGain: Double? = null
        var albumGain: Double? = null
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                for (j in 0 until metadata.length()) {
                    val (key, value) = when (val entry = metadata.get(j)) {
                        is TextInformationFrame -> (entry.description ?: "") to (entry.values.firstOrNull() ?: "")
                        is VorbisComment -> entry.key to entry.value
                        is InternalFrame -> entry.description to entry.text
                        else -> continue
                    }
                    when (key.lowercase()) {
                        "replaygain_track_gain" -> trackGain = VolumeLeveling.parseGain(value) ?: trackGain
                        "replaygain_album_gain" -> albumGain = VolumeLeveling.parseGain(value) ?: albumGain
                    }
                }
            }
        }
        val id = player.currentMediaItem?.mediaId?.toLongOrNull()
        val tagGain = VolumeLeveling.pick(mode, trackGain, albumGain)
        // The server's numbers: for a server song, or a phone song's server copy.
        val serverGain = id?.let { if (RemoteLibrary.isRemote(it)) it else Dedup.serverCopyOf(it) }
            ?.let { RemoteLibrary.track(this, it) }
            ?.let { VolumeLeveling.pick(mode, it.trackGain, it.albumGain) }
        // No ReplayGain anywhere? Use the app's own loudness scan, if this song has been scanned.
        val scanned = id?.let { LoudnessStore.get(this, it) }
        val scannedGain = VolumeLeveling.pick(mode, scanned?.trackGain, scanned?.albumGain)
        levelVolume = VolumeLeveling.volume(tagGain ?: serverGain ?: scannedGain).toFloat()
        player.volume = levelVolume * FineVolume.factor
    }

    // ---- Picking up where you left off ----

    /** Set once the saved queue has been put back (or there was none), so it isn't overwritten first. */
    private var restored = false
    private var queueChanged = true

    /** Saves the queue when it changed, and always the current song and position. Main thread. */
    private fun saveQueue() {
        if (!restored || !::player.isInitialized) return
        val count = player.mediaItemCount
        if (count == 0) return
        val index = player.currentMediaItemIndex
        val position = sessionPlayer.currentPosition.coerceAtLeast(0L)
        if (queueChanged) {
            queueChanged = false
            val ids = (0 until count).mapNotNull { player.getMediaItemAt(it).mediaId.toLongOrNull() }
            SavedQueue.saveQueue(this, ids, index, position, player.repeatMode)
        } else {
            SavedQueue.savePosition(this, index, position)
        }
    }

    /** The saved queue as playable items, with where to start. Blocking: call off the main thread. */
    private fun savedItems(): MediaSession.MediaItemsWithStartPosition? {
        val saved = SavedQueue.load(this) ?: return null
        val songs = saved.songIds.mapNotNull { library.song(it) }
        if (songs.isEmpty()) return null
        // If songs were deleted, start from the saved song (or the nearest one still there).
        val savedId = saved.songIds.getOrNull(saved.index)
        val start = songs.indexOfFirst { it.id == savedId }.takeIf { it >= 0 }
            ?: saved.songIds.take(saved.index).count { id -> songs.any { it.id == id } }.coerceAtMost(songs.lastIndex)
        val position = if (songs.getOrNull(start)?.id == savedId) saved.positionMs else 0L
        return MediaSession.MediaItemsWithStartPosition(songs.map { resolve(it.toMediaItem()) }, start, position)
    }

    /** On start, puts the last queue back (paused), unless something already started playing. */
    private fun restoreQueue() {
        browseIo.execute {
            val items = runCatching { savedItems() }.getOrNull()
            val saved = SavedQueue.load(this)
            handler.post {
                if (items != null && player.mediaItemCount == 0) {
                    player.setMediaItems(items.mediaItems, items.startIndex, items.startPositionMs)
                    saved?.let {
                        player.repeatMode = it.repeatMode
                        QueueShuffle.restore(it.shuffleOn, it.shuffleOriginal)
                    }
                    player.playWhenReady = false
                    player.prepare()
                }
                restored = true
                queueChanged = true
            }
        }
    }

    /** The song's length: from the player, or from the library when a stream doesn't say. */
    private fun lengthMs(): Long {
        val d = sessionPlayer.duration
        if (d != C.TIME_UNSET && d > 0) return d
        return player.currentMediaItem?.mediaMetadata?.durationMs?.takeIf { it > 0 } ?: C.TIME_UNSET
    }

    /**
     * Where a song's audio is, for a DLNA device to fetch through the phone (see [LanServer]):
     * the same choice as playing on the phone (phone copy, download, then stream), with its type.
     */
    private fun castSource(id: Long): LanServer.Source? {
        val uri = resolve(MediaItem.Builder().setMediaId(id.toString()).build()).localConfiguration?.uri ?: return null
        val mime = when (uri.scheme?.lowercase()) {
            "http", "https" ->
                if (RemoteLibrary.currentQuality(this) == StreamQuality.Original) Dlna.mimeForSuffix(RemoteLibrary.track(this, BetterCopy.streamIdFor(this, id) ?: id)?.suffix)
                else "audio/mpeg"
            else -> runCatching { contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("audio") }
                ?: Dlna.mimeForSuffix(uri.lastPathSegment?.substringAfterLast('.', ""))
        }
        return LanServer.Source(uri, mime)
    }

    /** Gives a media item its file or stream address, from the song id. */
    private fun resolve(item: MediaItem): MediaItem {
        val id = item.mediaId.toLongOrNull() ?: return item
        val quality = RemoteLibrary.currentQuality(this)
        // The phone's copy is compressed and the server has it lossless: stream that (BetterCopy).
        BetterCopy.streamIdFor(this, id)?.let { serverId ->
            RemoteLibrary.streamUri(this, serverId, quality)?.let { uri ->
                return item.buildUpon().setUri(uri).setCustomCacheKey(RemoteLibrary.cacheKey(serverId, quality)).build()
            }
        }
        // Always prefer a copy on the phone: the song itself, a matching phone song, or a download.
        val local = if (RemoteLibrary.isRemote(id)) {
            Dedup.phoneCopy[id]?.let { songUri(it) } ?: Downloads.localUri(this, id)
        } else null
        return when {
            // Downloaded to the phone: play the local copy (works offline).
            local != null -> item.buildUpon().setUri(local).build()
            RemoteLibrary.isRemote(id) -> {
                // Streamed song: server address at the right quality, with a stable cache key.
                val uri = RemoteLibrary.streamUri(this, id, quality)
                if (uri == null) item
                else item.buildUpon().setUri(uri).setCustomCacheKey(RemoteLibrary.cacheKey(id, quality)).build()
            }
            else -> item.buildUpon().setUri(songUri(id)).build()
        }
    }

    /** A song picked in Android Auto ("play:album:12|345") becomes the plain song item. */
    private fun plain(item: MediaItem): MediaItem {
        if (!item.mediaId.startsWith("play:")) return item
        val id = item.mediaId.substringAfterLast('|').toLongOrNull() ?: return item
        return library.song(id)?.toMediaItem() ?: item
    }

    private inner class SessionCallback : MediaLibrarySession.Callback {
        /** "Resume" from the system media controls or a headset after the app was closed. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = browseIo.submit<MediaSession.MediaItemsWithStartPosition> {
            savedItems() ?: throw IllegalStateException("Nothing to resume")
        }

        /** Items sent from the app (or Auto's "add to queue") arrive without their file URI. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { resolve(plain(it)) }.toMutableList())

        /**
         * Picking a song in Android Auto plays the whole list it's in, starting there; "Shuffle"
         * items and voice requests ("play Radiohead") are expanded here too.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val single = mediaItems.singleOrNull()
            val query = single?.requestMetadata?.searchQuery
            val ours = single != null && (single.mediaId.startsWith("play:") || single.mediaId.startsWith("shuffle:"))
            if (single == null || (!ours && query == null)) {
                val resolved = mediaItems.map { resolve(plain(it)) }
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(resolved, startIndex, startPositionMs))
            }
            return browseIo.submit<MediaSession.MediaItemsWithStartPosition> {
                val (songs, start) = if (ours) library.expand(single.mediaId) ?: (emptyList<Song>() to 0)
                else library.forVoice(query.orEmpty()) to 0
                val shuffled = ours && single.mediaId.startsWith("shuffle:")
                handler.post { if (shuffled) QueueShuffle.markShuffled(songs) else QueueShuffle.reset() }
                MediaSession.MediaItemsWithStartPosition(
                    songs.map { resolve(it.toMediaItem()) }, start, C.TIME_UNSET
                )
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = browseIo.submit<LibraryResult<MediaItem>> {
            library.refresh()
            LibraryResult.ofItem(library.root(), LibraryParams.Builder().setExtras(AutoLibrary.rootExtras()).build())
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browseIo.submit<LibraryResult<ImmutableList<MediaItem>>> {
            val all = library.children(parentId)
            if (all == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            else LibraryResult.ofItemList(pageOf(all, page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = browseIo.submit<LibraryResult<MediaItem>> {
            val item = library.item(mediaId)
            if (item == null) LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE) else LibraryResult.ofItem(item, null)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = browseIo.submit<LibraryResult<Void>> {
            val count = library.search(query).size
            handler.post { session.notifySearchResultChanged(browser, query, count, params) }
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = browseIo.submit<LibraryResult<ImmutableList<MediaItem>>> {
            LibraryResult.ofItemList(pageOf(library.searchItems(query), page, pageSize), params)
        }
    }

    private fun pageOf(all: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return all
        val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
        return all.subList(from, minOf(all.size, from + pageSize))
    }

    companion object {
        private const val TICK_MS = 1000L
    }
}
