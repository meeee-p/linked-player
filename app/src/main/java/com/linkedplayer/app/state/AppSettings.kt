package com.linkedplayer.app.state

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.linkedplayer.app.common.Saved
import com.linkedplayer.app.library.AlbumSort
import com.linkedplayer.app.library.Artist
import com.linkedplayer.app.library.Leveling
import com.linkedplayer.app.library.SongSort
import com.linkedplayer.app.library.ThemeMode
import com.linkedplayer.app.server.StreamQuality

/** The app's own settings ("settings" prefs). The server's, the watch's and Last.fm's are with those. */
class AppSettings(app: Application) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun onOff(key: String, usually: Boolean) = Saved(prefs.getBoolean(key, usually)) { prefs.edit { putBoolean(key, it) } }

    private inline fun <reified E : Enum<E>> choice(key: String, usually: E) =
        Saved(enumValues<E>().firstOrNull { it.name == prefs.getString(key, null) } ?: usually) { prefs.edit { putString(key, it.name) } }

    var theme by choice("theme", ThemeMode.System)
    var songSort by choice("songSort", SongSort.Artist)
    var albumSort by choice("albumSort", AlbumSort.Artist)
    var smartShuffle by onOff("smartShuffle", true)
    /** Takes effect from the next song (the player reads it when a song starts). */
    var leveling by choice("leveling", Leveling.Off)
    /** Hide server songs that are also on the phone (see [Dedup]). */
    var hideStreamingCopies by onOff("hideStreamingCopies", true)
    /** Offline, playlists show only the songs that can play now. */
    var onlyPlayable by onOff("onlyPlayable", false)
    var artColors by onOff("artColors", true)
    var flagMissingInfo by onOff("flagMissing", true)
    /** The quality to always download in, or null to ask each time. */
    var downloadQuality by Saved(StreamQuality.entries.firstOrNull { it.name == prefs.getString("downloadQuality", null) }) {
        prefs.edit { putString("downloadQuality", it?.name) }
    }
}
