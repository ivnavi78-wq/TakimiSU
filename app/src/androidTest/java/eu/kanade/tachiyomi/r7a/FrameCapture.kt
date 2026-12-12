package eu.kanade.tachiyomi.r7a

import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.test.platform.app.InstrumentationRegistry

// KMK -->
/** The callback and final snapshot share the main looper. A queued late callback cannot mutate the published list. */
internal class FrameCapture(private val window: Window) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val pending = mutableListOf<FrameMetrics>()
    private var lost = 0
    private var collecting = true
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, count ->
        if (collecting) {
            lost += count
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) pending.add(FrameMetrics(metrics))
        }
    }

    lateinit var frames: List<FrameMetrics>
        private set
    var dropped = 0
        private set

    init {
        instrumentation.runOnMainSync {
            window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }
    }

    override fun close() {
        instrumentation.runOnMainSync {
            if (!collecting) return@runOnMainSync
            collecting = false
            window.removeOnFrameMetricsAvailableListener(listener)
            frames = pending.toList()
            dropped = lost
        }
    }
}
// KMK <--
