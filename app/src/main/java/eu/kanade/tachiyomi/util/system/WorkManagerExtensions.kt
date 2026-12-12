package eu.kanade.tachiyomi.util.system

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

val Context.workManager: WorkManager
    get() = WorkManager.getInstance(this)

// KMK -->
internal fun WorkManager.unfinishedWork(name: String) =
    getWorkInfosForUniqueWorkFlow(name).map { jobs -> jobs.any { !it.state.isFinished } }

internal suspend fun WorkManager.enqueueIfIdle(name: String, request: OneTimeWorkRequest): Boolean {
    enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).result.await()
    // KEEP completes successfully even when it retains a different request.
    return getWorkInfoById(request.id).await() != null
}
// KMK <--

/**
 * Makes this worker run in the context of a foreground service.
 *
 * Note that this function is a no-op if the process is subject to foreground
 * service restrictions.
 *
 * Moving to foreground service context requires the worker to run a bit longer,
 * allowing Service.startForeground() to be called and avoiding system crash.
 */
// KMK --> Reports the WorkManager request result, not the lifetime of the service.
suspend fun CoroutineWorker.setForegroundSafely(): Boolean {
    try {
        setForeground(getForegroundInfo())
        delay(500)
        return true
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        logcat(LogPriority.ERROR, e) { "Not allowed to set foreground job" }
        return false
    }
}
// KMK <--
