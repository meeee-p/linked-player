package com.linkedplayer.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Playing on a DLNA device (like a HiBy player) instead of the phone: what the screens show, and
 * the requests they make. The playback service does the work (see [SessionPlayer]).
 * Everything here is used on the main thread.
 */
object Cast {
    /** Players found on the Wi-Fi. */
    var devices by mutableStateOf<List<DlnaDevice>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    /** The device playing now, or null for the phone. */
    var active by mutableStateOf<DlnaDevice?>(null)
        internal set
    var connecting by mutableStateOf<DlnaDevice?>(null)
        internal set
    /** Something to tell the user ("Lost connection to …"). */
    var message by mutableStateOf<String?>(null)
        internal set
    /** The device's volume, 0–100, or -1 when it doesn't say. */
    var volume by mutableIntStateOf(-1)
        internal set

    /** Set by the playback service while it runs. */
    internal var player: SessionPlayer? = null

    private val main = Handler(Looper.getMainLooper())

    fun search(context: Context) {
        if (searching) return
        searching = true
        message = null
        val app = context.applicationContext
        thread(name = "dlna-search") {
            runCatching {
                Dlna.discover(app) { d -> main.post { devices = devices.filterNot { it.id == d.id } + d } }
            }
            main.post { searching = false }
        }
    }

    /** Plays on [device], or back on the phone when it's null. */
    fun choose(device: DlnaDevice?) {
        val p = player
        if (p == null) {
            message = "Play something first, then pick where it plays."
            return
        }
        message = null
        p.select(device)
    }

    fun setVolume(value: Int) {
        player?.setRemoteVolume(value)
    }

    fun adjustVolume(delta: Int) {
        if (volume < 0) return
        setVolume((volume + delta).coerceIn(0, 100))
    }
}

/**
 * The player that the media session, notification, Android Auto, the watch and the app see.
 * Normally it is the phone's ExoPlayer (with the song's library length filled in when a stream
 * doesn't say). While casting, the ExoPlayer keeps the queue but stays stopped, and play, pause,
 * seek and volume go to the DLNA device instead; its position comes from asking the device.
 * When a song ends there, the next one in the queue is sent, so linked groups and shuffle work
 * exactly as on the phone.
 */
@OptIn(UnstableApi::class)
class SessionPlayer(
    context: Context,
    private val exo: ExoPlayer,
    private val sourceFor: (Long) -> LanServer.Source?,
) : ForwardingPlayer(exo) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    /** Commands to the device, in order. */
    private val commands = Executors.newSingleThreadExecutor()
    private val polls = Executors.newSingleThreadExecutor()
    private val volumes = Executors.newSingleThreadExecutor()
    private val server = LanServer(this.context) { id -> sourceFor(id) }
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    var device: DlnaDevice? = null
        private set
    val casting: Boolean get() = device != null

    // Cast state (main thread)
    @Volatile private var wantPlaying = false
    private var remoteState = "STOPPED"
    private var remotePos = 0L
    private var remotePosAt = 0L
    private var remoteDuration: Long? = null
    private var loading = false
    private var loadStartedAt = 0L
    private var replayed = false
    private var sawPlaying = false
    private var ended = false
    private var loadedId: String? = null
    @Volatile private var generation = 0
    private var pendingStartMs = 0L
    private var pendingSeekMs: Long? = null
    private var lastCommandAt = 0L
    private var failures = 0
    private var pollCount = 0
    private var pollInFlight = false
    @Volatile private var volumeTarget = -1

    // What listeners were last told
    private var toldPlayWhenReady = false
    private var toldIsPlaying = false
    private var toldState = Player.STATE_IDLE

    init {
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (!casting) return
                val current = exo.currentMediaItem
                if (current == null) {
                    if (loadedId != null) {
                        loadedId = null
                        wantPlaying = false
                        val d = device
                        if (d != null) commands.execute { runCatching { Dlna.stop(context, d) } }
                        tell()
                    }
                    return
                }
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || current.mediaId != loadedId) {
                    val start = pendingStartMs
                    pendingStartMs = 0L
                    loadCurrent(start)
                }
            }
        })
    }

    // ---- Choosing where to play ----

    fun select(target: DlnaDevice?) {
        if (target?.id == device?.id) return
        if (device != null) endCast(resume = true, quietly = false)
        if (target == null) return
        Cast.connecting = target
        commands.execute {
            val address = runCatching { Dlna.localAddress(context) }.getOrNull()
            val ok = address != null && server.start(address)
            val vol = if (ok) runCatching { Dlna.volume(context, target) }.getOrNull() else null
            // Check the device answers before handing playback over.
            val reachable = ok && runCatching { Dlna.transportState(context, target) }.isSuccess
            main.post {
                if (Cast.connecting?.id != target.id) return@post
                Cast.connecting = null
                when {
                    !ok -> Cast.message = "Couldn't start casting. Check that your phone is on Wi-Fi."
                    !reachable -> Cast.message = "${target.name} didn't answer. Check that it's on and on the same Wi-Fi."
                    else -> beginCast(target, vol)
                }
            }
        }
    }

    private fun beginCast(d: DlnaDevice, vol: Int?) {
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val playing = exo.playWhenReady
        // The phone stops (and lets go of its audio) but keeps the queue.
        exo.playWhenReady = false
        exo.stop()
        device = d
        Cast.active = d
        Cast.message = null
        Cast.volume = vol ?: -1
        wantPlaying = playing
        remoteState = "STOPPED"
        remotePos = pos
        remotePosAt = SystemClock.elapsedRealtime()
        ended = false
        failures = 0
        loadedId = null
        tellDevice()
        if (exo.currentMediaItem != null) loadCurrent(pos)
        tell()
        main.removeCallbacks(pollTask)
        main.postDelayed(pollTask, POLL_MS)
    }

    /** Back to the phone. [resume]: carry on playing there if the device was playing. */
    private fun endCast(resume: Boolean, quietly: Boolean) {
        val d = device ?: return
        val pos = currentPosition
        val playing = wantPlaying && !ended
        device = null
        Cast.active = null
        main.removeCallbacks(pollTask)
        generation++
        loadedId = null
        if (!quietly) commands.execute { runCatching { Dlna.stop(context, d) } }
        commands.execute { server.stop() }
        exo.prepare()
        if (exo.currentMediaItem != null) exo.seekTo(exo.currentMediaItemIndex, pos)
        exo.playWhenReady = resume && playing
        tellDevice()
        tell()
    }

    // ---- Sending songs ----

    private fun loadCurrent(startMs: Long) {
        val d = device ?: return
        val item = exo.currentMediaItem ?: return
        val id = item.mediaId.toLongOrNull() ?: return
        loadedId = item.mediaId
        loading = true
        loadStartedAt = SystemClock.elapsedRealtime()
        replayed = false
        sawPlaying = false
        ended = false
        pendingSeekMs = startMs.takeIf { it > 1000 }
        remotePos = startMs
        remotePosAt = SystemClock.elapsedRealtime()
        remoteDuration = item.mediaMetadata.durationMs?.takeIf { it > 0 }
        val gen = ++generation
        val md = item.mediaMetadata
        val title = md.title?.toString().orEmpty()
        val artist = md.artist?.toString().orEmpty()
        val album = md.albumTitle?.toString().orEmpty()
        val length = remoteDuration ?: 0L
        tell()
        commands.execute {
            if (gen != generation) return@execute
            try {
                val source = sourceFor(id) ?: throw IllegalStateException("This song can't be found")
                val url = server.songUrl(id, Dlna.suffixForMime(source.mime))
                val meta = Dlna.didl(title, artist, album, length, url, source.mime, server.artUrl(id))
                Dlna.setUri(context, d, url, meta)
                if (wantPlaying && gen == generation) Dlna.play(context, d)
            } catch (e: Exception) {
                com.linkedplayer.shared.DebugLog.warn("cast", "${d.name} couldn't play \"$title\"", e)
                main.post {
                    if (gen != generation || device?.id != d.id) return@post
                    Cast.message = "${d.name} couldn't play “$title”."
                    loading = false
                    // Skip it, like the phone does with a file it can't open.
                    if (wantPlaying && exo.hasNextMediaItem()) exo.seekToNextMediaItem() else { wantPlaying = false; tell() }
                }
            }
        }
    }

    // ---- Asking the device how it's doing ----

    private val pollTask = object : Runnable {
        override fun run() {
            poll()
            if (casting) main.postDelayed(this, POLL_MS)
        }
    }

    private fun poll() {
        val d = device ?: return
        if (pollInFlight) return
        pollInFlight = true
        val gen = generation
        val askVolume = pollCount++ % 5 == 0
        polls.execute {
            try {
                val state = Dlna.transportState(context, d)
                val (pos, dur) = runCatching { Dlna.position(context, d) }.getOrDefault(null to null)
                val vol = if (askVolume) runCatching { Dlna.volume(context, d) }.getOrNull() else null
                main.post { pollInFlight = false; onPoll(d, gen, state, pos, dur, vol) }
            } catch (e: Exception) {
                main.post { pollInFlight = false; onPollFailed(d) }
            }
        }
    }

    private fun onPoll(d: DlnaDevice, gen: Int, state: String, pos: Long?, dur: Long?, vol: Int?) {
        if (device?.id != d.id) return
        failures = 0
        if (vol != null && volumeTarget < 0) {
            if (vol != Cast.volume) { Cast.volume = vol; listeners.forEach { it.onDeviceVolumeChanged(vol, false) } }
        }
        if (gen != generation) return // a newer song was sent since we asked
        val now = SystemClock.elapsedRealtime()
        val before = currentPosition
        remoteState = state
        val active = state == "PLAYING" || state == "PAUSED_PLAYBACK"
        if (active) {
            if (state == "PLAYING") sawPlaying = true
            loading = false
            pendingSeekMs?.let { target ->
                pendingSeekMs = null
                remotePos = target
                remotePosAt = now
                commands.execute { runCatching { Dlna.seek(context, d, target) } }
            }
        }
        if (pos != null && pendingSeekMs == null && !loading) {
            remotePos = pos
            remotePosAt = now
        }
        if (dur != null && dur > 0) remoteDuration = dur
        // Sent a song but it never started: ask once more (some devices miss the first Play).
        if (loading && wantPlaying && !replayed && now - loadStartedAt > 6000 && (state == "STOPPED" || state == "NO_MEDIA_PRESENT")) {
            replayed = true
            commands.execute { runCatching { Dlna.play(context, d) } }
        }
        // Paused or played on the device itself: follow it (unless we just asked for something).
        if (active && !loading && now - lastCommandAt > 3000) wantPlaying = state == "PLAYING"
        // The song finished on the device: on to the next one.
        if (!loading && sawPlaying && wantPlaying && (state == "STOPPED" || state == "NO_MEDIA_PRESENT")) {
            onRemoteEnded()
            return
        }
        // Keep everyone's progress bar honest if the device drifted.
        val after = currentPosition
        if (kotlin.math.abs(after - before) > 1500) tellJump(before, after, Player.DISCONTINUITY_REASON_INTERNAL)
        tell()
    }

    private fun onPollFailed(d: DlnaDevice) {
        if (device?.id != d.id) return
        failures++
        if (failures >= 6) {
            endCast(resume = false, quietly = true)
            Cast.message = "Lost connection to ${d.name}. Playing on this phone (paused)."
        }
    }

    private fun onRemoteEnded() {
        sawPlaying = false
        val next = exo.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { exo.getMediaItemAt(it).mediaId.toLongOrNull() }
        when {
            SleepTimer.stopsAfter(exo.currentMediaItem?.mediaId?.toLongOrNull(), next) -> {
                SleepTimer.cancel()
                wantPlaying = false
                tell()
            }
            exo.repeatMode == Player.REPEAT_MODE_ONE -> loadCurrent(0)
            exo.hasNextMediaItem() -> exo.seekToNextMediaItem() // the transition sends it
            else -> {
                wantPlaying = false
                ended = true
                tell()
            }
        }
    }

    // ---- Volume ----

    fun setRemoteVolume(value: Int) {
        val d = device ?: return
        val v = value.coerceIn(0, 100)
        Cast.volume = v
        listeners.forEach { it.onDeviceVolumeChanged(v, false) }
        val idle = volumeTarget < 0
        volumeTarget = v
        if (!idle) return
        // Sends the latest value; drags in between are skipped.
        volumes.execute {
            var sent = -1
            while (true) {
                val t = volumeTarget
                if (t == sent || t < 0) break
                runCatching { Dlna.setVolume(context, d, t) }
                sent = t
            }
            volumeTarget = -1
        }
    }

    // ---- Telling the session ----

    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners.remove(listener)
    }

    private fun tell() {
        val pwr = playWhenReady
        val state = playbackState
        val playing = isPlaying
        val flags = FlagSet.Builder()
        if (pwr != toldPlayWhenReady) {
            toldPlayWhenReady = pwr
            listeners.forEach { it.onPlayWhenReadyChanged(pwr, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
            flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
        }
        if (state != toldState) {
            toldState = state
            listeners.forEach { it.onPlaybackStateChanged(state) }
            flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
        }
        if (playing != toldIsPlaying) {
            toldIsPlaying = playing
            listeners.forEach { it.onIsPlayingChanged(playing) }
            flags.add(Player.EVENT_IS_PLAYING_CHANGED)
        }
        val built = flags.build()
        if (built.size() > 0) listeners.forEach { it.onEvents(this, Player.Events(built)) }
    }

    private fun tellJump(oldMs: Long, newMs: Long, reason: Int) {
        val index = exo.currentMediaItemIndex
        val item = exo.currentMediaItem
        val old = Player.PositionInfo(null, index, item, null, index, oldMs, oldMs, C.INDEX_UNSET, C.INDEX_UNSET)
        val new = Player.PositionInfo(null, index, item, null, index, newMs, newMs, C.INDEX_UNSET, C.INDEX_UNSET)
        listeners.forEach { it.onPositionDiscontinuity(old, new, reason) }
        val flags = FlagSet.Builder().add(Player.EVENT_POSITION_DISCONTINUITY).build()
        listeners.forEach { it.onEvents(this, Player.Events(flags)) }
    }

    private fun tellDevice() {
        val info = deviceInfo
        listeners.forEach {
            it.onDeviceInfoChanged(info)
            it.onDeviceVolumeChanged(deviceVolume, false)
            it.onAvailableCommandsChanged(availableCommands)
        }
        val flags = FlagSet.Builder()
            .add(Player.EVENT_DEVICE_INFO_CHANGED)
            .add(Player.EVENT_DEVICE_VOLUME_CHANGED)
            .add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
            .build()
        listeners.forEach { it.onEvents(this, Player.Events(flags)) }
        toldPlayWhenReady = !playWhenReady // force a fresh report
        toldIsPlaying = !isPlaying
        toldState = -1
    }

    // ---- Player: state ----

    private fun knownLength(actual: Long): Long {
        if (actual != C.TIME_UNSET && actual > 0) return actual
        return exo.currentMediaItem?.mediaMetadata?.durationMs?.takeIf { it > 0 } ?: actual
    }

    override fun getPlayWhenReady(): Boolean = if (casting) wantPlaying else super.getPlayWhenReady()

    override fun isPlaying(): Boolean =
        if (casting) wantPlaying && !loading && remoteState == "PLAYING" else super.isPlaying()

    override fun getPlaybackState(): Int {
        if (!casting) return super.getPlaybackState()
        return when {
            exo.mediaItemCount == 0 -> Player.STATE_IDLE
            ended -> Player.STATE_ENDED
            wantPlaying && (loading || remoteState == "TRANSITIONING") -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
    }

    override fun getPlaybackSuppressionReason(): Int =
        if (casting) Player.PLAYBACK_SUPPRESSION_REASON_NONE else super.getPlaybackSuppressionReason()

    override fun getDuration(): Long =
        if (casting) remoteDuration ?: knownLength(C.TIME_UNSET) else knownLength(super.getDuration())

    override fun getContentDuration(): Long = duration

    override fun getCurrentPosition(): Long {
        val d = duration
        val p = if (casting) {
            remotePos + if (isPlaying) SystemClock.elapsedRealtime() - remotePosAt else 0L
        } else super.getCurrentPosition()
        return if (d != C.TIME_UNSET && d > 0) p.coerceIn(0L, d) else p.coerceAtLeast(0L)
    }

    override fun getContentPosition(): Long = if (casting) currentPosition else super.getContentPosition()

    override fun getBufferedPosition(): Long = if (casting) currentPosition else super.getBufferedPosition()

    override fun getContentBufferedPosition(): Long = if (casting) currentPosition else super.getContentBufferedPosition()

    override fun getTotalBufferedDuration(): Long = if (casting) 0L else super.getTotalBufferedDuration()

    // ---- Player: controls ----

    override fun play() {
        if (!casting) return super.play()
        val d = device ?: return
        lastCommandAt = SystemClock.elapsedRealtime()
        if (ended) {
            ended = false
            wantPlaying = true
            loadCurrent(0)
            return
        }
        wantPlaying = true
        if (loadedId == null || (!loading && (remoteState == "STOPPED" || remoteState == "NO_MEDIA_PRESENT") && sawPlaying)) {
            loadCurrent(currentPosition)
        } else {
            remotePosAt = SystemClock.elapsedRealtime()
            commands.execute { runCatching { Dlna.play(context, d) } }
        }
        tell()
    }

    override fun pause() {
        if (!casting) return super.pause()
        val d = device ?: return
        lastCommandAt = SystemClock.elapsedRealtime()
        remotePos = currentPosition
        remotePosAt = SystemClock.elapsedRealtime()
        wantPlaying = false
        commands.execute { runCatching { Dlna.pause(context, d) } }
        tell()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!casting) return super.setPlayWhenReady(playWhenReady)
        if (playWhenReady) play() else pause()
    }

    override fun prepare() {
        if (!casting) super.prepare()
    }

    override fun stop() {
        if (!casting) return super.stop()
        pause()
    }

    override fun seekTo(positionMs: Long) {
        if (!casting) return super.seekTo(positionMs)
        val d = device ?: return
        val old = currentPosition
        val target = positionMs.coerceAtLeast(0L)
        lastCommandAt = SystemClock.elapsedRealtime()
        if (ended) {
            ended = false
            loadCurrent(target)
            tellJump(old, target, Player.DISCONTINUITY_REASON_SEEK)
            return
        }
        remotePos = target
        remotePosAt = SystemClock.elapsedRealtime()
        if (loading || loadedId == null) {
            pendingSeekMs = target
        } else {
            commands.execute { runCatching { Dlna.seek(context, d, target) } }
        }
        tellJump(old, target, Player.DISCONTINUITY_REASON_SEEK)
        tell()
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (!casting) return super.seekTo(mediaItemIndex, positionMs)
        if (mediaItemIndex == exo.currentMediaItemIndex && loadedId == exo.currentMediaItem?.mediaId) {
            seekTo(if (positionMs == C.TIME_UNSET) 0L else positionMs)
        } else {
            pendingStartMs = if (positionMs == C.TIME_UNSET) 0L else positionMs
            exo.seekTo(mediaItemIndex, pendingStartMs)
        }
    }

    override fun seekToDefaultPosition() {
        if (!casting) return super.seekToDefaultPosition()
        seekTo(0L)
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        if (!casting) return super.seekToDefaultPosition(mediaItemIndex)
        seekTo(mediaItemIndex, 0L)
    }

    override fun seekBack() {
        if (!casting) return super.seekBack()
        seekTo((currentPosition - seekBackIncrement).coerceAtLeast(0L))
    }

    override fun seekForward() {
        if (!casting) return super.seekForward()
        seekTo(currentPosition + seekForwardIncrement)
    }

    override fun seekToPrevious() {
        if (!casting) return super.seekToPrevious()
        if (currentPosition > maxSeekToPreviousPosition || !exo.hasPreviousMediaItem()) seekTo(0L)
        else exo.seekToPreviousMediaItem()
    }

    override fun seekToNext() {
        if (!casting) return super.seekToNext()
        if (exo.hasNextMediaItem()) exo.seekToNextMediaItem()
    }

    // ---- Player: the device's volume (hardware volume buttons follow it while casting) ----

    override fun getDeviceInfo(): DeviceInfo =
        if (casting) DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(100).build()
        else super.getDeviceInfo()

    override fun getDeviceVolume(): Int = if (casting) Cast.volume.coerceAtLeast(0) else super.getDeviceVolume()

    override fun isDeviceMuted(): Boolean = if (casting) false else super.isDeviceMuted()

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun setDeviceVolume(volume: Int) {
        if (casting) setRemoteVolume(volume) else super.setDeviceVolume(volume)
    }

    override fun setDeviceVolume(volume: Int, flags: Int) {
        if (casting) setRemoteVolume(volume) else super.setDeviceVolume(volume, flags)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun increaseDeviceVolume() {
        if (casting) Cast.adjustVolume(5) else super.increaseDeviceVolume()
    }

    override fun increaseDeviceVolume(flags: Int) {
        if (casting) Cast.adjustVolume(5) else super.increaseDeviceVolume(flags)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun decreaseDeviceVolume() {
        if (casting) Cast.adjustVolume(-5) else super.decreaseDeviceVolume()
    }

    override fun decreaseDeviceVolume(flags: Int) {
        if (casting) Cast.adjustVolume(-5) else super.decreaseDeviceVolume(flags)
    }

    private val volumeCommands = intArrayOf(
        Player.COMMAND_GET_DEVICE_VOLUME,
        Player.COMMAND_SET_DEVICE_VOLUME,
        Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
        Player.COMMAND_ADJUST_DEVICE_VOLUME,
        Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
    )

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        return if (casting) base.buildUpon().addAll(*volumeCommands).build() else base
    }

    override fun isCommandAvailable(command: Int): Boolean =
        (casting && command in volumeCommands) || super.isCommandAvailable(command)

    override fun release() {
        if (casting) endCast(resume = false, quietly = false)
        commands.execute { server.stop() }
        commands.shutdown()
        polls.shutdown()
        volumes.shutdown()
        super.release()
    }

    companion object {
        private const val POLL_MS = 1000L
    }
}
