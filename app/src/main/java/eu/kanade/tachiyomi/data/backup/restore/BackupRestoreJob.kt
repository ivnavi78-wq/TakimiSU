package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

class BackupRestoreJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = BackupNotifier(context, restoreId = id)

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
            if (result != Result.retry()) {
                // KMK --> doWork returns before WorkManager durably publishes the terminal state.
                // Keep the input for replay if this process dies in that window.
                cleanUpAfterCompletion(context.applicationContext, id)
                // KMK <--
            }
            result
        } catch (e: CancellationException) {
            outcome = "cancelled"
            // KMK --> System stops may reschedule this same work. Do not announce a user cancellation.
            if (stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP) {
                cleanUpAfterCompletion(context.applicationContext, id)
                notifier.showRestoreError(context.stringResource(MR.strings.restoring_backup_canceled))
            }
            // KMK <--
            throw e
        } catch (e: Throwable) {
            outcome = "threw"
            throw e
        } finally {
            TakimiTimings.finish(token, outcome, reasonCounts = counts)
        }
    }

    private suspend fun runMeasuredWork(report: (String, Map<String, Int>?) -> Unit): Result {
        // KMK --> A pre-staging request may open its mutable URI only on its first attempt.
        val legacy = !inputData.getBoolean(STAGED_INPUT_KEY, false)
        val options = try {
            inputData.getBooleanArray(OPTIONS_KEY)?.let { RestoreOptions.fromBooleanArray(it) }
        } catch (_: IllegalArgumentException) {
            null
        }
        if (options == null || !options.canRestore() || (legacy && inputData.getString(LOCATION_URI_KEY).isNullOrBlank())) {
            report("worker_failure", mapOf("invalid_request" to 1))
            notifier.showRestoreError(context.stringResource(KMR.strings.takimi_restore_read_error))
            return Result.failure()
        }
        val isSync = inputData.getBoolean(SYNC_KEY, false)
        val store = RestoreInputStore(context)
        if (legacy && runAttemptCount == 0 && !store.progress(id).baseFile.exists()) {
            try {
                withContext(Dispatchers.IO) {
                    val uri = checkNotNull(inputData.getString(LOCATION_URI_KEY)).toUri()
                    val digest = store.stage(id, uri, inputData.getString(STAGED_DIGEST_KEY))
                    RestoreCheckpoint.open(store.progress(id), id, databaseOwner(), digest, options, isSync, requireExisting = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report("worker_failure", mapOf("stage_legacy_input" to 1))
                notifier.showRestoreError(context.stringResource(KMR.strings.takimi_restore_read_error))
                return Result.failure()
            }
        }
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

            var restorer: BackupRestorer? = null
            return try {
                setForegroundSafely()
                val operation = BackupRestorer(context, notifier, isSync)
                restorer = operation
                // KMK -->
                val start = SystemClock.elapsedRealtime()
                val (backup, checkpoint) = withContext(Dispatchers.IO) {
                    val caller = currentCoroutineContext()
                    val (decoded, digest) = BackupDecoder(context).decodeStagedSnapshot(id, inputData.getString(STAGED_DIGEST_KEY)) {
                        caller.ensureActive()
                    }
                    decoded to RestoreCheckpoint.open(store.progress(id), id, databaseOwner(), digest, options, isSync, requireExisting = legacy || inputData.getBoolean(CHECKPOINT_KEY, false))
                }
                val errors = operation.restore(backup, options, start, checkpoint = checkpoint)
                report(restoreOutcome(errors, operation.omittedFrozen), operation.diagnosticCounts())
                // KMK <--
                if (errors == 0) Result.success() else Result.failure()
            } catch (e: CancellationException) {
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

    // KMK -->
    private fun databaseOwner() = Injekt.get<Database>().editReceiptQueries.readOwner().executeAsOne()
    // KMK <--

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_RESTORE_PROGRESS,
            notifier.showRestoreProgress().build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    companion object {
        private val admission = Mutex()

        private fun cleanUpAfterCompletion(context: Context, id: UUID) {
            ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val finished = withTimeoutOrNull(60_000L) {
                        context.workManager.getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true }
                    }
                    if (finished != null) RestoreInputStore(context).remove(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Startup and the next request both prune finished jobs.
                    logcat(LogPriority.WARN) { "Restore input cleanup deferred" }
                }
            }
        }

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
            expectedDigest: String? = null,
        ): Boolean = withContext(Dispatchers.IO) {
            admission.withLock {
                val manager = context.workManager
                val store = RestoreInputStore(context)
                store.prune { manager.getWorkInfoById(it).await()?.state }
                if (manager.getWorkInfosForUniqueWork(TAG).await().any { !it.state.isFinished }) return@withLock false
                // KMK --> Pin all new requests, including file and persistent grants, across process death.
                val id = UUID.randomUUID()
                val owner = Injekt.get<Database>().editReceiptQueries.readOwner().executeAsOne()
                val digest = store.stage(id, uri, expectedDigest)
                var submitted = false
                try {
                    RestoreCheckpoint.open(store.progress(id), id, owner, digest, options, sync, requireExisting = false)
                    val inputData = workDataOf(
                        CHECKPOINT_KEY to true,
                        STAGED_INPUT_KEY to true,
                        STAGED_DIGEST_KEY to digest,
                        SYNC_KEY to sync,
                        OPTIONS_KEY to options.asBooleanArray(),
                    )
                    val request = OneTimeWorkRequestBuilder<BackupRestoreJob>().setId(id).addTag(TAG).setInputData(inputData).build()
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        // A worker may own the file even if waiting for enqueue throws. Prune orphaned files on restart.
                        submitted = true
                        manager.enqueueIfIdle(TAG, request).also { accepted ->
                            if (!accepted) store.remove(id)
                        }
                    }
                } finally {
                    if (!submitted) store.remove(id)
                }
                // KMK <--
            }
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
            // The running worker owns status cleanup in its finally block.
        }
    }
}

private const val TAG = "BackupRestore"

private const val CHECKPOINT_KEY = "restore_checkpoint"
private const val STAGED_DIGEST_KEY = "private_staged_digest"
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
