package app.fileviewer

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window

/**
 * Feeds [stats] with how long each frame of the app's window took, for the whole life of the process. The system reports the frames on a thread of their own, so
 * counting them costs the interface nothing. What is counted is in FrameStats.kt; the About dialog shows it and the bug report carries it.
 */
object FrameWatch {
    val stats = FrameStats()

    /** The rate of the screen as it was when the window was made (0 when unknown). */
    @Volatile
    var refreshHz = 0f
        private set

    private val thread by lazy { HandlerThread("frame-stats").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }

    /** Starts to count the frames of the window of [activity]. Returns what to call when that window is gone. */
    fun watch(activity: Activity): () -> Unit {
        val window = activity.window
        @Suppress("DEPRECATION")
        val rate = try {
            activity.windowManager.defaultDisplay.refreshRate
        } catch (e: Exception) {
            0f
        }
        refreshHz = rate
        // Before Android 12 the system does not say how long a frame had; two times the time of a step of the screen is what is called late there.
        val fallback = if (rate > 0f) (2_000_000_000.0 / rate).toLong() else 33_000_000L
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            // The first frame of a window is the making of the window, not a stutter.
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 1L) {
                val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else fallback
                stats.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION), deadline)
            }
        }
        return try {
            window.addOnFrameMetricsAvailableListener(listener, handler)
            val stop: () -> Unit = {
                try {
                    window.removeOnFrameMetricsAvailableListener(listener)
                } catch (e: Exception) {
                    // It was gone with the window.
                }
            }
            stop
        } catch (e: Exception) {
            val nothing: () -> Unit = {}
            nothing
        }
    }
}
