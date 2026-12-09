package eu.kanade.tachiyomi.data.library

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.core.view.doOnPreDraw
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity

/** Lifecycle callbacks are main-thread confined. Pre-draw is not a presented frame. */
internal class TakimiActivityTimings : Application.ActivityLifecycleCallbacks {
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
        val created = creation[activity]
        val resumed = resumes[activity]
        if (created == null && resumed == null) return
        activity.window.decorView.doOnPreDraw {
            if (activity.isFinishing || activity.isDestroyed) return@doOnPreDraw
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
        resumes.remove(activity)
        creation.remove(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
        creation.remove(activity)
        resumes.remove(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
