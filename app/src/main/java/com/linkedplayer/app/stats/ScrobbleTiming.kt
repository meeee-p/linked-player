package com.linkedplayer.app.stats

import android.content.Context
import androidx.core.content.edit
import com.linkedplayer.shared.ScrobbleChoices
import com.linkedplayer.shared.countsAsScrobble

/**
 * When a song is scrobbled, as chosen in Settings → Last.fm (prefs `settings`: `scrobblePercent`,
 * `scrobbleMinutes` with 0 = no time limit, `scrobbleMinLength` in seconds; same names as the
 * Windows app). Play counts and Stats keep the usual rule ([com.linkedplayer.shared.countsAsPlay]).
 */
object ScrobbleTiming {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun percent(c: Context) = prefs(c).getInt("scrobblePercent", ScrobbleChoices.DEFAULT_PERCENT)
    fun minutes(c: Context) = prefs(c).getInt("scrobbleMinutes", ScrobbleChoices.DEFAULT_MINUTES)
    fun shortest(c: Context) = prefs(c).getInt("scrobbleMinLength", ScrobbleChoices.DEFAULT_SHORTEST_SEC)

    fun save(c: Context, percent: Int, minutes: Int, shortest: Int) {
        prefs(c).edit { putInt("scrobblePercent", percent).putInt("scrobbleMinutes", minutes).putInt("scrobbleMinLength", shortest) }
    }

    fun counts(c: Context, playedMs: Long, lengthMs: Long): Boolean =
        countsAsScrobble(playedMs, lengthMs, percent(c), minutes(c), shortest(c))
}
