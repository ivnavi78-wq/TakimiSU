package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BackupRestoreJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = BackupNotifier(context)

    // KMK -->
    private val backupRestoreStatus: BackupRestoreStatus = Injekt.get()
    // KMK <--

    override suspend fun doWork(): Result = TakimiTimings.measureWorker(
        TakimiTimings.Metric.BACKUP_RESTORE,
    ) {
        runMeasuredWork()
    }

    private suspend fun runMeasuredWork(): Result {
        val uri = inputData.getString(LOCATION_URI_KEY)?.toUri()
        val options = try {
            inputData.getBooleanArray(OPTIONS_KEY)?.let { RestoreOptions.fromBooleanArray(it) }
        } catch (_: IllegalArgumentException) {
            return Result.failure()
        }

        if (uri == null || options == null || !options.canRestore()) {
            return Result.failure()
        }

        if (!RestoreMutationGate.mutex.tryLock()) return Result.retry()
        try {
            if (!RestoreMutationGate.canRestore(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus())) {
                notifier.showRestoreError("Восстановление не начато: завершите восстановление миграции в настройках TakimiSU")
                return Result.failure()
            }
            // KMK -->
            backupRestoreStatus.updateProgress(0f)
            backupRestoreStatus.start()
            // KMK <--

            val isSync = inputData.getBoolean(SYNC_KEY, false)

            return try {
                setForegroundSafely()
                val errors = BackupRestorer(context, notifier, isSync).restore(uri, options)
                if (errors == 0) Result.success() else Result.failure()
            } catch (e: CancellationException) {
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
                throw e
            } catch (e: Exception) {
                val category = crashCategory(e)
                logcat(LogPriority.ERROR) { "Restore failed: $category" }
                notifier.showRestoreError("Восстановление прервано ($category). Часть данных могла быть восстановлена.")
                Result.failure()
            } finally {
                withContext(NonCancellable) {
                    try {
                        context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)
                    } finally {
                        backupRestoreStatus.stop()
                    }
                }
            }
        } finally {
            RestoreMutationGate.mutex.unlock()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showRestoreProgress().build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        fun isRunning(context: Context): Boolean {
            return context.workManager.isRunning(TAG)
        }

        internal suspend fun isRunningAwait(context: Context): Boolean =
            context.workManager.getWorkInfosByTag(TAG).await().any { it.state == WorkInfo.State.RUNNING }

        fun start(
            context: Context,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
        ) {
            val inputData = workDataOf(
                LOCATION_URI_KEY to uri.toString(),
                SYNC_KEY to sync,
                OPTIONS_KEY to options.asBooleanArray(),
            )
            val request = OneTimeWorkRequestBuilder<BackupRestoreJob>()
                .addTag(TAG)
                .setInputData(inputData)
                .build()
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
            // The running worker owns status cleanup in its finally block.
        }
    }
}

private const val TAG = "BackupRestore"

private const val LOCATION_URI_KEY = "location_uri" // String
private const val SYNC_KEY = "sync" // Boolean
private const val OPTIONS_KEY = "options" // BooleanArray
