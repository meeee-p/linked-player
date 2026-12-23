package com.linkedplayer.app

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import com.linkedplayer.shared.DebugLog

/**
 * Notes in the debug log how smoothly the screen moved while the app was open: how many frames
 * took too long, and the slowest one. The glass bars blur what scrolls behind them, so if that's
 * too much for a phone, it shows here.
 */
internal object FrameLog {
    /** A frame slower than this is one the eye can catch (two frames at 60 a second). */
    private const val SLOW_NS = 32_000_000L

    private var frames = 0
    private var slow = 0
    private var worst = 0L

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        // The first frame of a window is always slow (it includes laying everything out).
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
        val took = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        frames++
        if (took > SLOW_NS) slow++
        if (took > worst) worst = took
    }

    fun start(activity: Activity) {
        frames = 0; slow = 0; worst = 0
        activity.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
    }

    fun stop(activity: Activity) {
        runCatching { activity.window.removeOnFrameMetricsAvailableListener(listener) }
        if (frames > 0) DebugLog.info("screen", "$slow of $frames frames were slow (worst ${worst / 1_000_000} ms)")
    }
}
