package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.AutomaticWorkPolicy
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.enqueueIfIdle
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.unfinishedWork
import eu.kanade.tachiyomi.util.system.workManager
import exh.util.WorkerUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

class BackupCreateJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = BackupNotifier(context)

    // KMK --> A verified partial archive still must not count as a complete backup.
    override suspend fun doWork(): Result {
        var outcome = "worker_failure"
        return TakimiTimings.measureWorker(TakimiTimings.Metric.BACKUP_CREATE, failureOutcome = { outcome }) {
            runMeasuredWork { outcome = "partial_backup" }
        }
    }

    private suspend fun runMeasuredWork(onPartial: () -> Unit): Result {
        // KMK <--
        val failureTiming = TakimiTimings.begin(TakimiTimings.Metric.BACKUP_FAILURE)
        val isAutoBackup = inputData.getBoolean(IS_AUTO_BACKUP_KEY, true)
        val preferences = Injekt.get<BackupPreferences>()
        fun skipAutomatic(): Boolean = isAutoBackup && (
            preferences.backupInterval().get() <= 0 ||
                AutomaticWorkPolicy.recentAttempt(
                    maxOf(preferences.lastBackupAttemptTimestamp().get(), preferences.lastAutoBackupTimestamp().get()),
                    System.currentTimeMillis(),
                )
            )
        if (skipAutomatic()) return Result.success()

        // Never reinterpret a malformed manual request as a default automatic export.
        val requestedLocation = inputData.getString(LOCATION_URI_KEY)
        val encodedOptions = inputData.getBooleanArray(OPTIONS_KEY)
        val options = try {
            BackupRequestPolicy.options(isAutoBackup, requestedLocation, encodedOptions)
        } catch (_: IllegalArgumentException) {
            TakimiTimings.finish(failureTiming, "invalid_request")
            return Result.failure()
        }
        if (isAutoBackup && BackupRestoreJob.isRunningAwait(context)) return Result.retry()

        val uri = if (isAutoBackup) {
            requestedLocation?.toUri() ?: getAutomaticBackupLocation()
        } else {
            requestedLocation?.toUri()
        } ?: run {
            TakimiTimings.finish(failureTiming, "missing_destination")
            return Result.failure()
        }

        if (!RestoreMutationGate.mutex.tryLock()) return Result.retry()
        var attempted = false
        return try {
            if (skipAutomatic()) return Result.success()
            // KMK --> Never rotate out good copies while an interrupted migration still has two owners.
            // Manual exports remain available for recovery. Read the journal only after taking the mutation gate.
            if (isAutoBackup && !RestoreMutationGate.canRestore(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus())) {
                return Result.retry()
            }
            // KMK <--
            preferences.lastBackupAttemptTimestamp().set(System.currentTimeMillis())
            attempted = true
            setForegroundSafely()
            val creator = BackupCreator(context, isAutoBackup)
            val location = creator.backup(uri, options)
            val unconfirmedFrozenCount = creator.unconfirmedFrozenCount
            if (unconfirmedFrozenCount > 0) {
                TakimiTimings.finish(failureTiming, "partial_backup", units = unconfirmedFrozenCount, reasonCounts = mapOf("frozen_legacy_unconfirmed" to unconfirmedFrozenCount))
                // KMK -->
                onPartial()
                notifier.showPartialBackup(unconfirmedFrozenCount)
                // KMK <--
                return Result.failure()
            }
            if (!isAutoBackup) {
                // The creator already verified the output. A notification lookup
                // failure is not a reason to report the completed write as failed.
                try {
                    UniFile.fromUri(context, location.toUri())?.let { notifier.showBackupComplete(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Backup written; completion notification unavailable" }
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val category = crashCategory(e)
            logcat(LogPriority.ERROR) { "Backup failed: $category" }
            val incomplete = e as? eu.kanade.tachiyomi.ui.manga.PortableSnapshotPolicy.IncompleteExport
            val reason = when {
                incomplete != null -> "unresolved_references"
                e is SecurityException -> "permission"
                e is java.io.IOException -> "io"
                e is IllegalArgumentException -> "validation"
                e is IllegalStateException -> "invalid_state"
                else -> "other"
            }
            TakimiTimings.finish(failureTiming, reason, units = incomplete?.missingReferences, reasonCounts = incomplete?.reasons)
            if (incomplete != null) {
                val detail = incomplete.reasons.entries.sortedByDescending { it.value }.take(4)
                    .joinToString(", ") { "${it.key}: ${it.value}" }
                notifier.showBackupError("Полный бэкап не записан: ${incomplete.missingReferences} несопоставленных ссылок ($detail). Предыдущие копии сохранены. Для срочной копии библиотеки отключите настройки приложения при ручном экспорте.")
            } else if (!isAutoBackup) {
                notifier.showBackupError("Не удалось создать резервную копию ($category)")
            }
            Result.failure()
        } finally {
            try {
                if (attempted) preferences.lastBackupAttemptTimestamp().set(System.currentTimeMillis())
                context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)
            } finally {
                RestoreMutationGate.mutex.unlock()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_BACKUP_PROGRESS,
            notifier.showBackupProgress(inputData.getBoolean(IS_AUTO_BACKUP_KEY, true)).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun getAutomaticBackupLocation(): Uri? {
        val storageManager = Injekt.get<StorageManager>()
        return storageManager.getAutomaticBackupsDirectory()?.uri
    }

    companion object {
        internal fun manualWork(context: Context) = context.workManager.unfinishedWork(TAG_MANUAL)

        private val scheduleReconcileMutex = Mutex()

        suspend fun reconcilePeriodicTask(context: Context): Boolean = scheduleReconcileMutex.withLock {
            val interval = Injekt.get<BackupPreferences>().backupInterval().get()
            val scheduled = isPeriodicBackupScheduled(context)
            if ((interval > 0) == scheduled) return@withLock scheduled
            setupTask(context).result.await()
            isPeriodicBackupScheduled(context)
        }

        fun setupTask(context: Context, prefInterval: Int? = null): Operation {
            val backupPreferences = Injekt.get<BackupPreferences>()
            val interval = prefInterval ?: backupPreferences.backupInterval().get()
            return if (interval > 0) {
                val constraints = Constraints(
                    requiresBatteryNotLow = true,
                )

                val request = PeriodicWorkRequestBuilder<BackupCreateJob>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .setInitialDelay(interval.toLong(), TimeUnit.HOURS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                    .addTag(TAG_AUTO)
                    .setConstraints(constraints)
                    .setInputData(workDataOf(IS_AUTO_BACKUP_KEY to true))
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
        }

        suspend fun startNow(context: Context, uri: Uri, options: BackupOptions): Boolean {
            val inputData = workDataOf(
                IS_AUTO_BACKUP_KEY to false,
                LOCATION_URI_KEY to uri.toString(),
                OPTIONS_KEY to options.asBooleanArray(),
            )
            val request = OneTimeWorkRequestBuilder<BackupCreateJob>()
                .addTag(TAG_MANUAL)
                .setInputData(inputData)
                .build()
            return context.workManager.enqueueIfIdle(TAG_MANUAL, request)
        }

        // KMK -->
        /**
         * Returns true if a periodic job is currently scheduled.
         * @param context The application context.
         * @return True if a periodic job is scheduled, false otherwise.
         * @throws Exception If there is an error retrieving the work info.
         */
        suspend fun isPeriodicBackupScheduled(context: Context): Boolean {
            return WorkerUtil.isPeriodicJobScheduled(context, TAG_AUTO)
        }
        // KMK <--
    }
}

private const val TAG_AUTO = "BackupCreator"
private const val TAG_MANUAL = "$TAG_AUTO:manual"

private const val IS_AUTO_BACKUP_KEY = "is_auto_backup" // Boolean
private const val LOCATION_URI_KEY = "location_uri" // String
private const val OPTIONS_KEY = "options" // BooleanArray
