package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.guava.await
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.LogPrivacy
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

/** Local-only audit; scheduled independently of the library network update interval. */
class TakimiAutoFreezeJob(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val prefs = Injekt.get<PreferenceStore>()
        if (!prefs.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false).get()) {
            return Result.success()
        }
        return try {
            TakimiLibraryAudit.init(applicationContext)
            TakimiV21Coordinator.runAutoFreezeAudit(force = false, preferenceStore = prefs)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // KMK -->
            Log.e(NAME, "Automatic freeze failed [${LogPrivacy.failure(e)}]")
            // KMK <--
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "TakimiAutoFreeze"

        suspend fun reconcile(context: Context, enabled: Boolean) {
            val wm = context.applicationContext.workManager
            if (enabled) {
                val request = PeriodicWorkRequestBuilder<TakimiAutoFreezeJob>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .addTag(NAME)
                    .build()
                wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request).result.await()
            } else {
                wm.cancelUniqueWork(NAME).result.await()
            }
        }
    }
}
