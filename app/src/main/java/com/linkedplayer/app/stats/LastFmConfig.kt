package com.linkedplayer.app.stats

import com.linkedplayer.app.BuildConfig

/**
 * Last.fm API credentials, filled in at build time (see README):
 * - GitHub builds: the LASTFM_API_KEY and LASTFM_API_SECRET repository secrets.
 * - Android Studio builds: the same two lines in local.properties.
 * Get a key free at https://www.last.fm/api/account/create
 */
object LastFmConfig {
    val API_KEY: String = BuildConfig.LASTFM_API_KEY
    val API_SECRET: String = BuildConfig.LASTFM_API_SECRET
}
