package eu.kanade.tachiyomi.data.library

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.core.view.doOnPreDraw
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity

/** Lifecycle callbacks are main-thread confined. Pre-draw is not a presented frame. */
internal class TakimiActivityTimings(
    private var firstProcessFrame: TakimiTimings.Token?,
) : Application.ActivityLifecycleCallbacks {
    private val frameSessions = mutableMapOf<Activity, FrameSession>()
    private val resumedActivities = mutableSetOf<Activity>()

    /** Called on main before an export or after a consent change. */
    fun refreshFrames() {
        for (activity in resumedActivities) {
            val session = frameSessions[activity]
            if (session != null && LibraryUpdateSummary.consentPreference(session.token.store).get() != session.token.consent) {
                stopFrames(activity, flush = false)
            }
            startFrames(activity)
        }
        frameSessions.values.forEach { it.flush() }
    }
    private class FrameSession(val token: TakimiTimings.Token, val window: Window) {
        var count = 0
        var deadlineCount = 0
        var missed = 0
        var dropped = 0
        var totalNs = 0L
        var maxNs = 0L
        var lastFlush = SystemClock.elapsedRealtime()
        lateinit var listener: Window.OnFrameMetricsAvailableListener

        fun flush() {
            if (count == 0 && dropped == 0) return
            try {
                TakimiTimings.enqueue(
                    token.store,
                    token.consent,
                    token.metric,
                    TakimiTimings.Sample(
                        elapsedMs = if (count == 0) 0L else totalNs / count / 1_000_000L,
                        outcome = "frame_window",
                        foregroundAtStart = token.foregroundAtStart,
                        frameCount = count,
                        deadlineCount = deadlineCount,
                        missedDeadlines = missed,
                        droppedCallbacks = dropped,
                        frameTotalNs = totalNs,
                        frameMaxNs = maxNs,
                    ),
                )
            } catch (_: Exception) {
                // Diagnostic failure must not affect rendering.
            }
            count = 0
            deadlineCount = 0
            missed = 0
            dropped = 0
            totalNs = 0L
            maxNs = 0L
            lastFlush = SystemClock.elapsedRealtime()
        }
    }

    private fun startFrames(activity: Activity) {
        if (frameSessions.containsKey(activity)) return
        val metric = when (activity) {
            is MainActivity -> TakimiTimings.Metric.MAIN_FRAMES
            is ReaderActivity -> TakimiTimings.Metric.READER_FRAMES
            else -> return
        }
        val token = TakimiTimings.begin(metric) ?: return
        val session = FrameSession(token, activity.window)
        session.listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            if (frameSessions[activity] !== session) return@OnFrameMetricsAvailableListener
            session.dropped += dropped
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
                val deadline = metrics.getMetric(FrameMetrics.DEADLINE)
                if (total >= 0L) {
                    session.count++
                    session.totalNs += total
                    session.maxNs = maxOf(session.maxNs, total)
                    if (deadline > 0L) {
                        session.deadlineCount++
                        if (total >= deadline) session.missed++
                    }
                }
            }
            if (SystemClock.elapsedRealtime() - session.lastFlush >= 15_000L) {
                if (LibraryUpdateSummary.consentPreference(token.store).get() != token.consent) {
                    stopFrames(activity, flush = false)
                } else {
                    session.flush()
                }
            }
        }
        try {
            session.window.addOnFrameMetricsAvailableListener(session.listener, Handler(Looper.getMainLooper()))
            frameSessions[activity] = session
        } catch (_: Exception) {
            // Window metrics may be unavailable.
        }
    }

    private fun stopFrames(activity: Activity, flush: Boolean = true) {
        val session = frameSessions.remove(activity) ?: return
        runCatching { session.window.removeOnFrameMetricsAvailableListener(session.listener) }
        if (flush) session.flush()
    }

    private val creation = mutableMapOf<Activity, TakimiTimings.Token>()
    private val resumes = mutableMapOf<Activity, TakimiTimings.Token>()

    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
        val metric = when (activity) {
            is MainActivity -> TakimiTimings.Metric.MAIN_CREATE_PREDRAW
            is ReaderActivity -> TakimiTimings.Metric.READER_CREATE_PREDRAW
            else -> return
        }
        TakimiTimings.begin(metric)?.let { creation[activity] = it }
    }

    override fun onActivityPreResumed(activity: Activity) {
        val metric = when (activity) {
            is MainActivity -> TakimiTimings.Metric.MAIN_RESUME_PREDRAW
            is ReaderActivity -> TakimiTimings.Metric.READER_RESUME_PREDRAW
            else -> return
        }
        if (creation.containsKey(activity)) return
        TakimiTimings.begin(metric)?.let { resumes[activity] = it }
    }

    override fun onActivityResumed(activity: Activity) {
        resumedActivities.add(activity)
        startFrames(activity)
        val created = creation[activity]
        val resumed = resumes[activity]
        val first = firstProcessFrame.takeIf { activity is MainActivity || activity is ReaderActivity }
        if (created == null && resumed == null && first == null) return
        activity.window.decorView.doOnPreDraw {
            if (activity.isFinishing || activity.isDestroyed) return@doOnPreDraw
            if (first != null && firstProcessFrame === first) {
                firstProcessFrame = null
                TakimiTimings.finish(first)
            }
            if (created != null && creation[activity] === created) {
                creation.remove(activity)
                TakimiTimings.finish(created)
            }
            if (resumed != null && resumes[activity] === resumed) {
                resumes.remove(activity)
                TakimiTimings.finish(resumed)
            }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        resumedActivities.remove(activity)
        stopFrames(activity)
        TakimiTimings.finish(resumes.remove(activity), "cancelled")
        TakimiTimings.finish(creation.remove(activity), "cancelled")
    }

    override fun onActivityDestroyed(activity: Activity) {
        resumedActivities.remove(activity)
        stopFrames(activity)
        TakimiTimings.finish(creation.remove(activity), "cancelled")
        TakimiTimings.finish(resumes.remove(activity), "cancelled")
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
