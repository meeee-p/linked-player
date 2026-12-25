package com.linkedplayer.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.media3.session.MediaButtonReceiver
import com.linkedplayer.app.library.ArtLoader
import com.linkedplayer.app.ui.parts.Accent
import kotlin.concurrent.thread

/**
 * The home-screen widget: what's playing (cover, title, artist), previous / play-pause / next,
 * and Shuffle favorites. The playback service calls [update] when the song or play state changes.
 *
 * The buttons send media-button presses to Media3's MediaButtonReceiver, which starts the player
 * (resuming the last queue if needed), like a headset button. Shuffle favorites opens the app.
 */
class NowPlayingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    companion object {
        const val ACTION_SHUFFLE_FAVORITES = "com.linkedplayer.app.SHUFFLE_FAVORITES"

        private fun prefs(context: Context) = context.getSharedPreferences("widget", Context.MODE_PRIVATE)

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, NowPlayingWidget::class.java))

        /** Draws the widgets again from what was last saved (e.g. after the accent color changed). */
        fun refresh(context: Context) {
            val p = prefs(context)
            render(context, p.getLong("songId", 0L).takeIf { it != 0L }, p.getString("title", null), p.getString("artist", null), p.getBoolean("playing", false))
        }

        /** The song or play state changed (from the playback service). Cheap when there's no widget. */
        fun update(context: Context, songId: Long?, title: String?, artist: String?, playing: Boolean) {
            val app = context.applicationContext
            val p = prefs(app)
            val same = p.getLong("songId", 0L) == (songId ?: 0L) && p.getBoolean("playing", false) == playing && p.getString("title", null) == title
            p.edit { putLong("songId", songId ?: 0L).putString("title", title).putString("artist", artist).putBoolean("playing", playing) }
            if (same || ids(app).isEmpty()) return
            render(app, songId, title, artist, playing)
        }

        private fun render(context: Context, songId: Long?, title: String?, artist: String?, playing: Boolean) {
            val app = context.applicationContext
            val widgetIds = ids(app)
            if (widgetIds.isEmpty()) return
            // Text and buttons right away, then the cover once it's loaded.
            val views = views(app, title, artist, playing)
            AppWidgetManager.getInstance(app).updateAppWidget(widgetIds, views)
            if (songId != null) thread(name = "widget-art") {
                val art = runCatching { ArtLoader.load(app, songId, 240) }.getOrNull() ?: return@thread
                val withArt = views(app, title, artist, playing).apply { setImageViewBitmap(R.id.widget_art, art) }
                AppWidgetManager.getInstance(app).updateAppWidget(widgetIds, withArt)
            }
        }

        private fun views(context: Context, title: String?, artist: String?, playing: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_now_playing)
            v.setTextViewText(R.id.widget_title, title ?: "Linked Player")
            v.setTextViewText(R.id.widget_artist, if (title == null) "Nothing playing" else artist.orEmpty())
            v.setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
            // The accent color chosen in Settings → Appearance.
            val accent = Accent.saved(context)
            v.setInt(R.id.widget_shuffle, "setColorFilter", accent.color.toArgb())
            v.setOnClickPendingIntent(R.id.widget_prev, mediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            v.setOnClickPendingIntent(R.id.widget_play, mediaButton(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            v.setOnClickPendingIntent(R.id.widget_next, mediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT))
            v.setOnClickPendingIntent(R.id.widget_shuffle, openApp(context, ACTION_SHUFFLE_FAVORITES, 1))
            v.setOnClickPendingIntent(R.id.widget_art, openApp(context, Intent.ACTION_MAIN, 2))
            v.setOnClickPendingIntent(R.id.widget_title, openApp(context, Intent.ACTION_MAIN, 2))
            return v
        }

        private fun mediaButton(context: Context, keyCode: Int): PendingIntent {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                .setComponent(ComponentName(context, MediaButtonReceiver::class.java))
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            return PendingIntent.getBroadcast(context, keyCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun openApp(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getActivity(
                context, 100 + code,
                Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
