package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.enqueueIfIdle
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.unfinishedWork
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    override suspend fun doWork(): Result {
        val token = TakimiTimings.begin(TakimiTimings.Metric.BACKUP_RESTORE)
        var outcome = "worker_failure"
        var counts: Map<String, Int>? = null
        return try {
            val result = runMeasuredWork { code, reasons ->
                outcome = code
                counts = reasons
            }
            if (inputData.getBoolean(STAGED_INPUT_KEY, false) && result != Result.retry()) {
                RestoreInputStore(context).file(id).delete()
            }
            result
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Throwable) {
            outcome = "threw"
            throw e
        } finally {
            TakimiTimings.finish(token, outcome, reasonCounts = counts)
        }
    }

    private suspend fun runMeasuredWork(report: (String, Map<String, Int>?) -> Unit): Result {
        // KMK --> Requests queued by earlier builds retain their original URI.
        val uri = if (inputData.getBoolean(STAGED_INPUT_KEY, false)) {
            null
        } else {
            inputData.getString(LOCATION_URI_KEY)?.toUri() ?: return Result.failure()
        }
        // KMK <--
        val options = try {
            inputData.getBooleanArray(OPTIONS_KEY)?.let { RestoreOptions.fromBooleanArray(it) }
        } catch (_: IllegalArgumentException) {
            return Result.failure()
        }

        // KMK -->
        if (options == null || !options.canRestore()) return Result.failure()
        // KMK <--

        if (!RestoreMutationGate.mutex.tryLock()) {
            report("worker_retry", mapOf("mutation_busy" to 1))
            return Result.retry()
        }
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

            var restorer: BackupRestorer? = null
            return try {
                setForegroundSafely()
                val operation = BackupRestorer(context, notifier, isSync)
                restorer = operation
                // KMK -->
                val errors = if (uri == null) {
                    val start = SystemClock.elapsedRealtime()
                    val caller = currentCoroutineContext()
                    val backup = BackupDecoder(context).decodeStaged(id) { caller.ensureActive() }
                    operation.restore(backup, options, start)
                } else {
                    operation.restore(uri, options)
                }
                report(restoreOutcome(errors, operation.omittedFrozen), operation.diagnosticCounts())
                // KMK <--
                if (errors == 0) Result.success() else Result.failure()
            } catch (e: CancellationException) {
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
                throw e
            } catch (e: Exception) {
                val category = crashCategory(e)
                val stage = restorer?.stage ?: "foreground"
                report("worker_failure", restorer?.diagnosticCounts().orEmpty() + mapOf("stage_$stage" to 1, "exception_$category" to 1))
                logcat(LogPriority.ERROR) { "Restore failed at $stage: $category" }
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
        private val admission = Mutex()

        internal suspend fun pruneStagedInputs(context: Context) {
            admission.withLock {
                RestoreInputStore(context).prune { context.workManager.getWorkInfoById(it).await()?.state }
            }
        }

        internal fun restoreWork(context: Context) = context.workManager.unfinishedWork(TAG)

        internal suspend fun isRunningAwait(context: Context): Boolean =
            context.workManager.getWorkInfosByTag(TAG).await().any { it.state == WorkInfo.State.RUNNING }

        suspend fun start(
            context: Context,
            uri: Uri,
            options: RestoreOptions,
            sync: Boolean = false,
        ): Boolean = withContext(Dispatchers.IO) {
            admission.withLock {
                val manager = context.workManager
                val store = RestoreInputStore(context)
                store.prune { manager.getWorkInfoById(it).await()?.state }
                if (manager.getWorkInfosForUniqueWork(TAG).await().any { !it.state.isFinished }) return@withLock false
                val stage = uri.scheme == "content" && context.contentResolver.persistedUriPermissions.none {
                    it.uri == uri && it.isReadPermission
                }
                val inputData = workDataOf(
                    LOCATION_URI_KEY to if (stage) null else uri.toString(),
                    STAGED_INPUT_KEY to stage,
                    SYNC_KEY to sync,
                    OPTIONS_KEY to options.asBooleanArray(),
                )
                val request = OneTimeWorkRequestBuilder<BackupRestoreJob>().addTag(TAG).setInputData(inputData).build()
                val id = request.id
                if (stage) store.stage(id, uri)
                // Once submitted the request can already be running, even if the initiating screen closes.
                withContext(NonCancellable) {
                    manager.enqueueIfIdle(TAG, request).also { accepted ->
                        if (stage && !accepted) store.file(id).delete()
                    }
                }
            }
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
            // The running worker owns status cleanup in its finally block.
        }
    }
}

private const val TAG = "BackupRestore"

private const val STAGED_INPUT_KEY = "private_staged_input"
private const val LOCATION_URI_KEY = "location_uri" // String
private const val SYNC_KEY = "sync" // Boolean
private const val OPTIONS_KEY = "options" // BooleanArray

// KMK -->
internal fun restoreOutcome(errors: Int, omittedFrozen: Int): String = when {
    errors > 0 -> "worker_failure"
    omittedFrozen > 0 -> "restored_partial_backup"
    else -> "worker_success"
}
// KMK <--
