package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor

class SyncDataJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = SyncNotifier(context)

    // KMK -->
    private val syncStatus: SyncStatus = Injekt.get()
    // KMK <--

    override suspend fun doWork(): Result {
        if (!Injekt.get<SyncPreferences>().isSyncEnabled()) return Result.success()
        if (tags.contains(TAG_AUTO)) {
            if (!context.isOnline()) {
                return Result.retry()
            }
            // Find a running manual worker. If exists, try again later
            if (context.workManager.isRunning(TAG_MANUAL)) {
                return Result.retry()
            }
        }

        if (!RestoreMutationGate.mutex.tryLock()) return Result.retry()
        try {
            if (!RestoreMutationGate.canRestore(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus())) {
                notifier.showSyncError("Синхронизация отложена: завершите восстановление миграции в настройках TakimiSU")
                return Result.failure()
            }
            syncStatus.start()
            return try {
                setForegroundSafely()
                SyncManager(context).syncData()
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val category = crashCategory(e)
                logcat(LogPriority.ERROR) { "Sync failed: $category" }
                notifier.showSyncError("Синхронизация не завершена ($category)")
                Result.failure()
            } finally {
                withContext(NonCancellable) { syncStatus.stop() }
            }
        } finally {
            RestoreMutationGate.mutex.unlock()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_SYNC_PROGRESS,
            notifier.showSyncProgress().build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        private const val TAG_JOB = "SyncDataJob"
        private const val TAG_AUTO = "$TAG_JOB:auto"
        private const val TAG_AUTO_NOW = "$TAG_JOB:auto:now"
        const val TAG_MANUAL = "$TAG_JOB:manual"

        fun isRunning(context: Context): Boolean {
            return context.workManager.isRunning(TAG_JOB)
        }

        fun setupTask(context: Context, prefInterval: Int? = null) {
            val syncPreferences = Injekt.get<SyncPreferences>()
            val interval = if (syncPreferences.isSyncEnabled()) prefInterval ?: syncPreferences.syncInterval().get() else 0

            if (interval > 0) {
                val request = PeriodicWorkRequestBuilder<SyncDataJob>(
                    interval.toLong(),
                    TimeUnit.MINUTES,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG_JOB)
                    .addTag(TAG_AUTO)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
        }

        fun startNow(context: Context, manual: Boolean = false) {
            if (!Injekt.get<SyncPreferences>().isSyncEnabled()) return
            val wm = context.workManager
            if (wm.isRunning(TAG_JOB)) {
                // Already running either as a scheduled or manual job
                return
            }
            val tag = if (manual) TAG_MANUAL else TAG_AUTO
            val request = OneTimeWorkRequestBuilder<SyncDataJob>()
                .addTag(TAG_JOB)
                .addTag(tag)
                .build()
            context.workManager.enqueueUniqueWork(tag, ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            val wm = appContext.workManager
            val query = WorkQuery.Builder.fromTags(listOf(TAG_JOB))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            val running = wm.getWorkInfos(query)
            val direct = Executor { it.run() }
            // get() is called only after completion; no UI thread wait.
            running.addListener({
                try {
                    for (info in running.get()) {
                        val cancelled = wm.cancelWorkById(info.id).result
                        if (info.periodicityInfo != null) {
                            cancelled.addListener({
                                try {
                                    cancelled.get()
                                    if (Injekt.get<SyncPreferences>().isSyncEnabled()) {
                                        setupTask(appContext)
                                    }
                                } catch (_: Exception) {
                                    logcat(LogPriority.WARN) { "Unable to reschedule cancelled sync" }
                                }
                            }, direct)
                        }
                    }
                    // The worker owns status and mutex cleanup in its finally block.
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Unable to cancel active sync" }
                }
            }, direct)
        }
    }
}
