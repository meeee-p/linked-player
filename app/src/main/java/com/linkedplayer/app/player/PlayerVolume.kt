package com.linkedplayer.app.player

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.linkedplayer.app.library.Dedup
import com.linkedplayer.app.library.Leveling
import com.linkedplayer.app.server.RemoteLibrary
import com.linkedplayer.shared.VolumeLeveling

/**
 * How loud the player itself plays: volume leveling, times the fine volume of Now Playing's bar
 * ([FineVolume]), times the sleep timer's fade. Main thread.
 */
@OptIn(UnstableApi::class)
internal class PlayerVolume(private val context: Context, private val player: ExoPlayer) : Player.Listener {
    private var level = 1f
    /** 1, or less while the sleep timer fades the music out. */
    var fade = 1f
        set(value) {
            if (field == value) return
            field = value
            update()
        }

    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    // Leveling changed in Settings: the playing song follows at once. (Kept in a field: SharedPreferences holds its listeners weakly.)
    private val onSetting = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "leveling") onTracksChanged(player.currentTracks) }

    init {
        FineVolume.onChange = ::update
        settings.registerOnSharedPreferenceChangeListener(onSetting)
        player.addListener(this)
    }

    fun close() {
        FineVolume.onChange = null
        settings.unregisterOnSharedPreferenceChangeListener(onSetting)
    }

    private fun update() { player.volume = level * FineVolume.factor * fade }

    /**
     * Levels a song by its ReplayGain tags (read by the player from MP3, FLAC, Ogg/Opus and M4A
     * metadata), else the server's numbers for it (a converted stream loses its tags, and a phone
     * file may have none while its server copy does), else the app's own loudness scan. Songs with
     * none of these play at full volume. The rule itself is [VolumeLeveling] (:core).
     */
    override fun onTracksChanged(tracks: Tracks) {
        val mode = settings.getString("leveling", null) ?: Leveling.Off.name
        level = if (mode == Leveling.Off.name) 1f else {
            val id = player.currentMediaItem?.mediaId?.toLongOrNull()
            val tags = tagsOf(tracks)
            val fromTags = VolumeLeveling.pick(mode, tags["replaygain_track_gain"], tags["replaygain_album_gain"])
            // The server's numbers: for a server song, or a phone song's server copy.
            fun fromServer() = id?.let { if (RemoteLibrary.isRemote(it)) it else Dedup.serverCopyOf(it) }
                ?.let { RemoteLibrary.track(context, it) }?.let { VolumeLeveling.pick(mode, it.trackGain, it.albumGain) }
            fun fromScan() = id?.let { LoudnessStore.get(context, it) }?.let { VolumeLeveling.pick(mode, it.trackGain, it.albumGain) }
            VolumeLeveling.volume(fromTags ?: fromServer() ?: fromScan()).toFloat()
        }
        update()
    }

    /** The gains (dB) in the song's tags, by the tag's name in small letters. */
    private fun tagsOf(tracks: Tracks): Map<String, Double> = buildMap {
        for (group in tracks.groups) for (i in 0 until group.length) {
            val metadata = group.getTrackFormat(i).metadata ?: continue
            for (j in 0 until metadata.length()) {
                val (name, value) = when (val entry = metadata.get(j)) {
                    is TextInformationFrame -> entry.description.orEmpty() to entry.values.firstOrNull().orEmpty()
                    is VorbisComment -> entry.key to entry.value
                    is InternalFrame -> entry.description to entry.text
                    else -> continue
                }
                if (name.startsWith("replaygain_", ignoreCase = true)) VolumeLeveling.parseGain(value)?.let { put(name.lowercase(), it) }
            }
        }
    }
}
