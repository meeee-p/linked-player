package com.linkedplayer.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.linkedplayer.shared.countsAsPlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

enum class RepeatMode { Off, All, One }
enum class QueueShuffle { Off, Shuffle, Smart }
/** Where the playing song comes from, for the pill in Now Playing. */
enum class SongSource(val label: String) { Local("On this PC"), Downloaded("Downloaded"), Streaming("Streaming") }

/** An output device from mpv's list ("wasapi/{id}" and a readable name). */
data class AudioDevice(val name: String, val description: String)

/**
 * The player: a queue of songs played by libmpv. mpv's own playlist only ever holds the playing
 * song and the next one (preloaded, so songs follow each other without a gap); the queue itself
 * (linked shuffle, Up Next, repeat) lives here, as on the phones. Plays are counted with the shared
 * rule, History and Last.fm follow, and the queue is saved to resume where you left off.
 *
 * Sound: WASAPI shared mode by default (Windows mixes it with other sounds; the volume slider,
 * EQ and volume leveling work). Bit-perfect turns on WASAPI exclusive mode: the app takes the
 * output device for itself and sends the file's samples untouched at their own sample rate, so
 * the volume slider, EQ and leveling are off (use the DAC's volume).
 */
object Player {
    private var mpv: Mpv? = null
    var available by mutableStateOf(true)
        private set

    var queue by mutableStateOf<List<Song>>(emptyList())
        private set
    var index by mutableStateOf(0)
        private set
    val current: Song? get() = queue.getOrNull(index)
    val upNext: List<Song> get() = if (index + 1 < queue.size) queue.subList(index + 1, queue.size) else emptyList()
    var playing by mutableStateOf(false)
        private set
    var position by mutableStateOf(0.0)
        private set
    var duration by mutableStateOf(0.0)
        private set
    /** How far ahead the stream has loaded, in seconds. */
    var buffered by mutableStateOf(0.0)
        private set
    var source by mutableStateOf(SongSource.Local)
        private set
    var streamQuality by mutableStateOf<StreamQuality?>(null)
        private set
    /** The copy that's playing: the song itself, or its better server copy. */
    var playingFrom by mutableStateOf<Song?>(null)
        private set
    /** What mpv says about the sound: the file's format and what goes to the device. */
    var formatInfo by mutableStateOf("")
        private set
    var outputInfo by mutableStateOf("")
        private set
    var repeatMode by mutableStateOf(RepeatMode.Off)
        private set
    var shuffle by mutableStateOf(QueueShuffle.Off)
        private set
    private var unshuffled: List<Song>? = null
    /** The playlist the queue came from (its own links count when shuffling). */
    var playlistId by mutableStateOf<String?>(null)
        private set

    // Settings
    var volume by mutableStateOf(Prefs.double("volume", 80.0))
        private set
    var bitPerfect by mutableStateOf(Prefs.bool("bitPerfect", false))
        private set
    var device by mutableStateOf(Prefs.string("audioDevice") ?: "auto")
        private set
    /** "no", "track" or "album". */
    var leveling by mutableStateOf(Prefs.string("replaygain") ?: "no")
        private set
    var devices by mutableStateOf<List<AudioDevice>>(emptyList())
        private set

    // Sleep timer and A–B loop
    var sleepAt by mutableStateOf<Long?>(null)
        private set
    var sleepAtEndOfSong by mutableStateOf(false)
        private set
    var loopA by mutableStateOf<Double?>(null)
        private set
    var loopB by mutableStateOf<Double?>(null)
        private set

    // Counting the playing song
    private var startedAt = 0L
    private var playedSeconds = 0.0
    private var lastTick = 0.0
    private var counted = false
    private var inHistory = false
    private var nowPlayingSent = false
    private val triedFallback = HashSet<String>()

    /** mpv's playlist entry id → the queue index it plays. */
    private val entries = HashMap<Long, Int>()
    private var pendingSeek: Double? = null
    private var tickJob: Job? = null
    private var lastSaved = 0L
    var minimized = false

    fun start() {
        val m = Mpv.create()
        if (m == null) { available = false; return }
        mpv = m
        m.option("vo", "null")
        m.option("video", "no")
        m.option("audio-display", "no")
        m.option("terminal", "no")
        m.option("config", "no")
        m.option("input-default-bindings", "no")
        m.option("ytdl", "no")
        m.option("idle", "yes")
        m.option("keep-open", "no")
        m.option("prefetch-playlist", "yes")
        m.option("gapless-audio", "weak")
        m.option("cache", "yes")
        // Load well ahead: the network can rest between bursts, and seeking back is instant.
        m.option("demuxer-max-bytes", "200MiB")
        m.option("demuxer-readahead-secs", "600")
        m.option("user-agent", "LinkedPlayer/${BuildInfo.VERSION} (Windows)")
        m.option("ao", "wasapi")
        m.option("volume-max", "100")
        m.option("replaygain-clip", "no")
        if (m.initialize() < 0) { available = false; mpv = null; return }
        applyOptions(m)
        if (!bitPerfect) m.set("volume", "${volume.toInt()}")
        m.observe("pause", MpvLib.FORMAT_FLAG, 1)
        m.observe("duration", MpvLib.FORMAT_DOUBLE, 2)
        Thread({ eventLoop(m) }, "mpv-events").apply { isDaemon = true }.start()
        refreshDevices()
        tickJob = appScope.launch {
            while (isActive) {
                tick()
                delay(if (minimized) 2000 else 500)
            }
        }
    }

    /** The sound settings mpv needs (also called when they change). */
    private fun applyOptions(m: Mpv) {
        m.set("audio-exclusive", if (bitPerfect) "yes" else "no")
        m.set("audio-device", device)
        m.set("replaygain", if (bitPerfect) "no" else leveling)
        m.set("af", if (bitPerfect) "" else Equalizer.filterChain())
        if (bitPerfect) m.set("volume", "100")
    }

    /** After a sound setting changed: apply it now (the output is reopened when the mode changes). */
    fun applyAudioSettings(reopen: Boolean = false) {
        val m = mpv ?: return
        applyOptions(m)
        if (!bitPerfect) m.set("volume", "${volume.toInt()}")
        if (reopen) m.command("ao-reload")
    }

    fun changeBitPerfect(on: Boolean) { bitPerfect = on; Prefs.set("bitPerfect", on); applyAudioSettings(reopen = true) }
    fun changeDevice(name: String) {
        device = name
        Prefs.set("audioDevice", name)
        Equalizer.switchDevice(name) // its own EQ, if "Equalizer per output" is on
        applyAudioSettings(reopen = true)
    }
    fun changeLeveling(mode: String) { leveling = mode; Prefs.set("replaygain", mode); applyAudioSettings() }
    fun changeVolume(v: Double) {
        volume = v.coerceIn(0.0, 100.0)
        Prefs.set("volume", volume)
        if (!bitPerfect) mpv?.set("volume", "${volume.toInt()}")
    }

    fun refreshDevices() {
        val json = mpv?.get("audio-device-list") ?: return
        devices = runCatching {
            Files.json.parseToJsonElement(json).jsonArray.map { d ->
                val o = d.jsonObject
                AudioDevice(o.str("name"), o.str("description"))
            }
        }.getOrDefault(emptyList())
    }

    // ---------------- Starting playback ----------------

    fun play(all: List<Song>, startAt: Int = 0, playlistId: String? = null) {
        // Offline: leave out what can't play now, starting from the song that was clicked.
        val start = all.getOrNull(startAt)
        val songs = Offline.playable(all)
        val startAt = start?.let { s -> songs.indexOfFirst { it.id == s.id } }?.takeIf { it >= 0 } ?: 0
        if (songs.isEmpty()) { if (all.isNotEmpty()) App.showSnack("Offline: none of these songs are on this PC."); return }
        // A linked group always plays from its first song (as on the phones).
        val byId = songs.associateBy { it.id }
        val gid = if (playlistId == FAVORITES) null else playlistId
        val (ids, from) = LinkedBlocks.arrange(songs.map { it.id }, startAt.coerceIn(0, songs.size - 1)) { App.group(it, gid)?.songIds }
        queue = ids.mapNotNull { byId[it] }
        index = from.coerceIn(0, queue.size - 1)
        shuffle = QueueShuffle.Off
        unshuffled = null
        this.playlistId = playlistId
        load(true)
    }

    /** Shuffles keeping linked songs together (smart: artists spread out) and plays. */
    fun shufflePlay(all: List<Song>, smart: Boolean = App.smartShuffle, playlistId: String? = null) {
        val songs = Offline.playable(all)
        if (songs.isEmpty()) { if (all.isNotEmpty()) App.showSnack("Offline: none of these songs are on this PC."); return }
        queue = App.linkedShuffle(songs, smart, playlistId)
        index = 0
        unshuffled = songs
        shuffle = if (smart) QueueShuffle.Smart else QueueShuffle.Shuffle
        this.playlistId = playlistId
        load(true)
    }

    fun playNext(all: List<Song>) {
        val songs = Offline.playable(all)
        if (songs.isEmpty()) return
        if (queue.isEmpty()) { play(songs); return }
        queue = queue.toMutableList().apply { addAll(index + 1, songs) }
        unshuffled = unshuffled?.plus(songs)
        rebuildNext(); saveSoon()
        App.showSnack(if (songs.size == 1) "Playing next" else "${songs.size} songs playing next")
    }

    fun addToQueue(all: List<Song>) {
        val songs = Offline.playable(all)
        if (songs.isEmpty()) return
        if (queue.isEmpty()) { play(songs); return }
        queue = queue + songs
        unshuffled = unshuffled?.plus(songs)
        rebuildNext(); saveSoon()
        App.showSnack(if (songs.size == 1) "Added to queue" else "Added ${songs.size} songs to queue")
    }

    fun jumpToUpNext(offset: Int) {
        val target = index + 1 + offset
        if (target !in queue.indices) return
        index = target
        load(true)
    }

    fun removeFromUpNext(offset: Int) {
        val i = index + 1 + offset
        if (i !in queue.indices) return
        val removed = queue[i]
        queue = queue.toMutableList().apply { removeAt(i) }
        unshuffled = unshuffled?.filter { it.id != removed.id }
        rebuildNext(); saveSoon()
    }

    fun moveInUpNext(from: Int, to: Int) {
        val rest = upNext.toMutableList()
        if (from !in rest.indices || to !in rest.indices) return
        rest.add(to, rest.removeAt(from))
        queue = queue.subList(0, index + 1) + rest
        rebuildNext(); saveSoon()
    }

    /**
     * Links the Up Next songs at [offsets] (in the order picked) everywhere, and gathers them in
     * the queue right after the first one picked, as on the Android phone.
     */
    fun linkInUpNext(offsets: List<Int>) {
        val rest = upNext
        val picked = offsets.distinct().filter { it in rest.indices }
        if (picked.size < 2) { App.showSnack("Select at least 2 songs to link"); return }
        App.link(picked.map { rest[it].id })
        queue = queue.subList(0, index + 1) + com.linkedplayer.shared.QueueLink.gatherItems(rest, picked)
        rebuildNext(); saveSoon()
    }

    // ---------------- Controls ----------------

    fun toggle() = if (playing) pause() else resume()

    fun resume() {
        val m = mpv ?: return
        if (current == null) return
        if (m.get("idle-active") == "yes") { load(true); return }
        m.set("pause", "no")
    }

    fun pause() {
        mpv?.set("pause", "yes")
        save()
    }

    fun next() {
        if (queue.isEmpty()) return
        val target = when {
            index + 1 < queue.size -> index + 1
            repeatMode == RepeatMode.All -> 0
            else -> return
        }
        index = target
        load(true)
    }

    /** Back to the start of the song, or the previous song in its first 3 seconds. */
    fun previous() {
        if (position > 3 || index == 0) { seek(0.0); return }
        index -= 1
        load(true)
    }

    fun seek(seconds: Double) {
        val t = seconds.coerceAtLeast(0.0)
        mpv?.command("seek", "%.3f".format(java.util.Locale.ROOT, t), if (source == SongSource.Streaming) "absolute" else "absolute+exact")
        position = t
        lastTick = t
    }

    fun cycleRepeat() {
        repeatMode = when (repeatMode) { RepeatMode.Off -> RepeatMode.All; RepeatMode.All -> RepeatMode.One; RepeatMode.One -> RepeatMode.Off }
        rebuildNext(); saveSoon()
    }

    /** Up Next's shuffle: reshuffles what's after the playing song (the rest of its linked group stays right after it), or puts the queue back. */
    fun changeShuffle(mode: QueueShuffle) {
        val playingSong = current
        if (playingSong == null) { shuffle = mode; return }
        if (mode == QueueShuffle.Off) {
            val original = unshuffled
            val at = original?.indexOfFirst { it.id == playingSong.id } ?: -1
            if (original != null && at >= 0) { queue = original.subList(at, original.size); index = 0 }
            unshuffled = null
        } else {
            if (unshuffled == null) unshuffled = queue
            val groupRest = App.group(playingSong.id, playlistId)?.songIds?.dropWhile { it != playingSong.id }?.drop(1) ?: emptyList()
            val rest = upNext
            val stay = rest.filter { it.id in groupRest }.sortedBy { groupRest.indexOf(it.id) }
            val others = rest.filter { it.id !in groupRest }
            queue = listOf(playingSong) + stay + App.linkedShuffle(others, mode == QueueShuffle.Smart, playlistId)
            index = 0
        }
        shuffle = mode
        rebuildNext(); saveSoon()
    }

    // Sleep timer and A–B loop
    fun sleep(minutes: Int) { sleepAt = System.currentTimeMillis() + minutes * 60_000L; sleepAtEndOfSong = false }
    fun sleepAtEndOfThisSong() { sleepAt = null; sleepAtEndOfSong = true }
    fun cancelSleep() { sleepAt = null; sleepAtEndOfSong = false; if (!bitPerfect) mpv?.set("volume", "${volume.toInt()}") }
    val anyToolOn: Boolean get() = sleepAt != null || sleepAtEndOfSong || loopA != null

    fun setLoopPoint() {
        val m = mpv ?: return
        when {
            loopA == null -> { loopA = position; m.set("ab-loop-a", "%.3f".format(java.util.Locale.ROOT, position)) }
            loopB == null && position > (loopA ?: 0.0) + 1 -> { loopB = position; m.set("ab-loop-b", "%.3f".format(java.util.Locale.ROOT, position)) }
            else -> clearLoop()
        }
    }

    fun clearLoop() {
        loopA = null; loopB = null
        mpv?.set("ab-loop-a", "no"); mpv?.set("ab-loop-b", "no")
    }

    // ---------------- Loading songs into mpv ----------------

    private class Resolved(val url: String, val from: Song, val source: SongSource, val quality: StreamQuality?)

    /** A PC song plays from its file (unless the server has a better copy); a server song from its download, else streams. */
    private fun resolve(s: Song, fallback: Boolean): Resolved? {
        if (s.isLocal) {
            if (!fallback) App.betterServerCopy(s)?.let { better -> stream(better, false)?.let { return it } }
            return s.path?.let { Resolved(it, s, SongSource.Local, null) }
        }
        Downloads.fileFor(s.id)?.let { return Resolved(it.absolutePath, s, SongSource.Downloaded, null) }
        return stream(s, fallback)
    }

    private fun stream(s: Song, fallback: Boolean): Resolved? {
        val c = App.server ?: return null
        val q = if (fallback) StreamQuality.High else App.quality
        return Resolved(Subsonic.streamUrl(c, s.id, q), s, SongSource.Streaming, q)
    }

    private val nextIndex: Int?
        get() = when {
            queue.isEmpty() -> null
            repeatMode == RepeatMode.One -> index
            index + 1 < queue.size -> index + 1
            repeatMode == RepeatMode.All -> 0
            else -> null
        }

    private var currentResolved: Resolved? = null
    private var nextLoaded: Int? = null
    /** mpv's entry id of the playing song. */
    private var currentEntry: Long? = null

    /** Puts the current song (and the next behind it) into mpv. */
    private fun load(play: Boolean, startAt: Double? = null) {
        val m = mpv ?: run { App.showSnack("Playback isn't available: libmpv is missing."); return }
        val song = current ?: return
        val r = resolve(song, song.id in triedFallback) ?: run { App.showSnack("Can't play ${song.title}: no server connected"); return }
        entries.clear()
        nextLoaded = null
        currentResolved = r
        pendingSeek = startAt
        m.set("pause", if (play) "no" else "yes")
        m.command("loadfile", r.url, "replace")
        currentEntry = rememberEntry(index)
        appendNext()
        startedSong(song)
        saveSoon()
    }

    /** The id mpv gave the entry just added (the last in its playlist). */
    private fun rememberEntry(queueIndex: Int): Long? {
        val m = mpv ?: return null
        val count = m.get("playlist-count")?.toIntOrNull() ?: return null
        val id = m.get("playlist/${count - 1}/id")?.toLongOrNull() ?: return null
        entries[id] = queueIndex
        return id
    }

    private fun appendNext() {
        val m = mpv ?: return
        val n = nextIndex ?: return
        val s = queue.getOrNull(n) ?: return
        val r = resolve(s, s.id in triedFallback) ?: return
        m.command("loadfile", r.url, "append")
        rememberEntry(n)
        nextLoaded = n
    }

    /** The queue changed after the playing song: make sure the right song is loaded behind it. */
    private fun rebuildNext() {
        val m = mpv ?: return
        if (m.get("idle-active") == "yes") return
        if (nextLoaded != null && nextLoaded == nextIndex && queue.getOrNull(nextLoaded!!)?.id == queue.getOrNull(nextIndex ?: -1)?.id) return
        // Keep only the playing song in mpv's playlist, then add the right next one.
        m.command("playlist-clear")
        entries.keys.retainAll { it == currentEntry }
        nextLoaded = null
        appendNext()
    }

    private fun startedSong(s: Song) {
        startedAt = System.currentTimeMillis() / 1000
        playedSeconds = 0.0
        lastTick = 0.0
        counted = false
        inHistory = false
        nowPlayingSent = false
        position = 0.0
        duration = s.duration
        buffered = 0.0
        val r = currentResolved
        source = r?.source ?: if (s.isLocal) SongSource.Local else SongSource.Streaming
        streamQuality = r?.quality
        playingFrom = r?.from ?: s
        // Logged once the file is loaded, with how long that took.
        startingSong = "\"${s.title}\" (${source.label}${streamQuality?.let { ", " + it.name } ?: ""})"
        startingAt = System.currentTimeMillis()
        formatInfo = ""
        outputInfo = ""
        clearLoop()
    }

    // ---------------- mpv's events ----------------

    private fun eventLoop(m: Mpv) {
        while (true) {
            val e = m.read(m.waitEvent(-1.0))
            when (e.id) {
                MpvLib.EVENT_SHUTDOWN -> return
                MpvLib.EVENT_NONE -> continue
                MpvLib.EVENT_PROPERTY_CHANGE -> {
                    val d = e.data ?: continue
                    val format = d.getInt(Native_POINTER_SIZE.toLong())
                    val value = d.getPointer(Native_POINTER_SIZE * 2L)
                    when (e.userdata) {
                        1L -> if (format == MpvLib.FORMAT_FLAG && value != null) { val paused = value.getInt(0) != 0; onMain { playing = !paused; if (paused) save() } }
                        2L -> if (format == MpvLib.FORMAT_DOUBLE && value != null) { val dur = value.getDouble(0); onMain { if (dur > 0) duration = dur } }
                    }
                }
                MpvLib.EVENT_START_FILE -> {
                    val entry = e.data?.getLong(0) ?: continue
                    onMain { startedEntry(entry) }
                }
                MpvLib.EVENT_FILE_LOADED -> onMain { fileLoaded() }
                MpvLib.EVENT_AUDIO_RECONFIG -> onMain { readFormats() }
                MpvLib.EVENT_END_FILE -> {
                    val d = e.data ?: continue
                    val reason = d.getInt(0)
                    val entry = d.getLong(8)
                    onMain { endedEntry(entry, reason) }
                }
            }
        }
    }

    private val Native_POINTER_SIZE = com.sun.jna.Native.POINTER_SIZE

    private fun onMain(f: () -> Unit) { appScope.launch(Dispatchers.Main) { f() } }

    /** mpv moved on to the entry behind the playing one: the next song started, with no gap. */
    private fun startedEntry(entry: Long) {
        if (entry == currentEntry) return // the song loadfile just started
        val i = entries[entry] ?: return
        if (i == nextLoaded) {
            currentEntry = entry
            if (sleepAtEndOfSong) { sleepAtEndOfSong = false; mpv?.set("pause", "yes") }
            index = i
            val s = current ?: return
            currentResolved = resolve(s, s.id in triedFallback)
            nextLoaded = null
            entries.keys.retainAll { it == entry }
            startedSong(s)
            mpv?.command("playlist-clear")
            appendNext()
            saveSoon()
        }
    }

    private var startingSong: String? = null
    private var startingAt = 0L

    private fun fileLoaded() {
        startingSong?.let { DebugLog.info("player", "Playing $it, started in ${System.currentTimeMillis() - startingAt} ms"); startingSong = null }
        pendingSeek?.let { t -> pendingSeek = null; seek(t) }
        readFormats()
    }

    private fun readFormats() {
        val m = mpv ?: return
        val codec = m.get("audio-codec-name").orEmpty().uppercase()
        val rate = m.get("audio-params/samplerate")?.toIntOrNull() ?: 0
        val fmt = m.get("audio-params/format").orEmpty()
        val outRate = m.get("audio-out-params/samplerate")?.toIntOrNull() ?: 0
        val outFmt = m.get("audio-out-params/format").orEmpty()
        formatInfo = listOf(codec, if (rate > 0) "${rate / 1000.0} kHz".replace(".0 kHz", " kHz") else "", fmt).filter { it.isNotBlank() }.joinToString(" · ")
        outputInfo = if (outRate > 0) "${if (bitPerfect) "Exclusive" else "Shared"} · ${outRate / 1000.0} kHz · $outFmt".replace(".0 kHz", " kHz") else ""
    }

    private fun endedEntry(entry: Long, reason: Int) {
        val i = entries[entry]
        // A stream that stopped well before the end (connection dropped): worth knowing.
        if (reason == MpvLib.END_EOF && i == index && source == SongSource.Streaming) {
            val s = queue.getOrNull(i)
            if (s != null && s.duration > 30 && position > 3 && position < s.duration - 10) {
                DebugLog.warn("player", "Stream of \"${s.title}\" ended early at ${formatTime(position)} of ${formatTime(s.duration)}")
            }
        }
        if (reason == MpvLib.END_ERROR && i != null) {
            val s = queue.getOrNull(i) ?: return
            DebugLog.warn("player", "\"${s.title}\" couldn't play" + if (s.id !in triedFallback && !s.isLocal) "; trying MP3 instead" else "")
            if (s.id !in triedFallback && !s.isLocal) {
                triedFallback += s.id
                if (i == index) load(true) else rebuildNext()
            } else if (i == index) {
                App.showSnack("Couldn't play ${s.title}")
                next()
            }
            return
        }
        // The last song ended with nothing behind it: stay on it, ready to play again.
        if (reason == MpvLib.END_EOF && i == index && nextLoaded == null) {
            playing = false
            load(false)
        }
    }

    // ---------------- Twice a second ----------------

    private fun tick() {
        val m = mpv ?: return
        val s = current ?: return
        val t = m.getDouble("time-pos") ?: return
        position = t
        m.getDouble("demuxer-cache-time")?.let { buffered = it }
        if (!playing) { lastTick = t; return }
        val delta = t - lastTick
        if (delta > 0 && delta < (if (minimized) 6.0 else 2.0)) playedSeconds += delta
        lastTick = t
        if (!inHistory && playedSeconds >= 10) { inHistory = true; App.addHistory(s) }
        if (!nowPlayingSent && playedSeconds >= 2) { nowPlayingSent = true; LastFm.nowPlaying(s) }
        val length = if (duration > 0) duration else s.duration
        if (!counted && countsAsPlay((playedSeconds * 1000).toLong(), (length * 1000).toLong())) {
            counted = true
            App.recordPlay(s, startedAt, length)
            LastFm.scrobble(s, startedAt, length)
        }
        sleepAt?.let { at ->
            val left = at - System.currentTimeMillis()
            if (left <= 0) { sleepAt = null; pause(); if (!bitPerfect) m.set("volume", "${volume.toInt()}") }
            else if (left < 10_000 && !bitPerfect) m.set("volume", "${(volume * left / 10_000).toInt()}")
        }
        if (System.currentTimeMillis() - lastSaved > 30_000) save()
    }

    // ---------------- Resume where you left off ----------------

    @Serializable
    private data class Saved(val ids: List<String>, val index: Int, val position: Double, val repeat: String, val shuffle: String, val playlistId: String?)

    private var saveJob: Job? = null
    private fun saveSoon() { saveJob?.cancel(); saveJob = appScope.launch { delay(1000); save() } }

    private fun save() {
        lastSaved = System.currentTimeMillis()
        val saved = Saved(queue.map { it.id }, index, position, repeatMode.name, shuffle.name, playlistId)
        appScope.launch(Dispatchers.IO) { Files.save(saved, Saved.serializer(), "queue.json") }
    }

    private var restored = false

    /** Puts the last queue back, paused, once the library is loaded. */
    fun restore() {
        if (restored || queue.isNotEmpty()) return
        restored = true
        val saved = Files.load(Saved.serializer(), "queue.json") ?: return
        val list = saved.ids.mapNotNull { App.song(it) }
        if (list.isEmpty()) return
        queue = list
        index = saved.index.coerceIn(0, list.size - 1)
        repeatMode = runCatching { RepeatMode.valueOf(saved.repeat) }.getOrDefault(RepeatMode.Off)
        shuffle = runCatching { QueueShuffle.valueOf(saved.shuffle) }.getOrDefault(QueueShuffle.Off)
        playlistId = saved.playlistId
        load(false, saved.position.takeIf { it > 1 })
    }

    fun shutdown() {
        save()
        mpv?.command("quit")
    }

    suspend fun radio(seed: Song) = withContext(Dispatchers.Main) { Radio.start(seed) }
}
