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
import androidx.work.workDataOf
import eu.kanade.domain.sync.SyncConnectionGeneration
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class SyncDataJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = SyncNotifier(context)

    // KMK -->
    private val syncStatus: SyncStatus = Injekt.get()
    // KMK <--

    override suspend fun doWork(): Result {
        val token = TakimiTimings.begin(TakimiTimings.Metric.SYNC)
        var outcome = "returned"
        var reasons: Map<String, Int>? = null
        return try {
            runMeasuredWork { code, counts ->
                outcome = code
                reasons = counts
            }
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Throwable) {
            outcome = "threw"
            throw e
        } finally {
            TakimiTimings.finish(token, outcome, reasonCounts = reasons)
        }
    }

    private suspend fun runMeasuredWork(report: (String, Map<String, Int>?) -> Unit): Result {
        fun disabled(): Result {
            report("sync_disabled", null)
            return Result.success()
        }

        fun defer(reason: String): Result {
            report(reason, null)
            return Result.retry()
        }
        fun enabledForRequest(): Boolean {
            val preferences = Injekt.get<SyncPreferences>()
            val periodic = TAG_AUTO in tags && TAG_AUTO_NOW !in tags
            // KMK -->
            if (!preferences.isSyncEnabled()) return false
            return if (periodic) {
                preferences.syncInterval().get() > 0
            } else {
                inputData.getString(REQUEST_REVISION) == preferences.requestRevision()
            }
            // KMK <--
        }
        if (!enabledForRequest()) return disabled()
        if (tags.contains(TAG_AUTO)) {
            if (!context.isOnline()) {
                return defer("sync_offline")
            }
            // Find a running manual worker. If exists, try again later
            if (context.workManager.getWorkInfosByTag(TAG_MANUAL).await().any { it.state == WorkInfo.State.RUNNING }) {
                return defer("sync_manual_running")
            }
        }

        if (!RestoreMutationGate.mutex.tryLock()) return defer("sync_mutation_busy")
        try {
            // KMK -->
            currentCoroutineContext().ensureActive()
            if (!enabledForRequest()) return disabled()
            syncStatus.updateProgress(0f)
            // KMK <--
            if (!RestoreMutationGate.canRestore(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus())) {
                report("sync_migration_pending", null)
                notifier.showSyncError("Синхронизация отложена: завершите восстановление миграции в настройках TakimiSU")
                return Result.failure()
            }
            syncStatus.start()
            var stage = SyncStage.FOREGROUND
            return try {
                setForegroundSafely()
                currentCoroutineContext().ensureActive()
                if (!enabledForRequest()) return disabled()
                // KMK -->
                val result = SyncManager(context).syncData { stage = it }
                if (result.conflictTitles > 0 || result.deferredHistory > 0) {
                    val counts = buildMap {
                        if (result.deferredHistory > 0) put("history_missing_chapter", result.deferredHistory)
                        if (result.favoriteConflicts > 0) put("favorite_clock_conflicts", result.favoriteConflicts)
                        if (result.conflictTitles > result.favoriteConflicts) {
                            put("duplicate_chapter_titles", result.conflictTitles - result.favoriteConflicts)
                            put("duplicate_chapter_rows", result.duplicateRows)
                        }
                    }
                    val reason = when {
                        result.favoriteConflicts > 0 -> "sync_favorite_conflicts"
                        result.conflictTitles > 0 -> "sync_chapter_conflicts"
                        else -> "sync_history_deferred"
                    }
                    report(reason, counts)
                }
                // An already uploaded snapshot needs chapter refresh, not automatic sync retry.
                // KMK <--
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val category = crashCategory(e)
                val signal = eu.kanade.tachiyomi.network.SourceFailureSignal.from(e)
                val reasons = buildMap {
                    put("exception_$category", 1)
                    if (e is eu.kanade.tachiyomi.data.sync.service.SyncSnapshotPolicy.InvalidSnapshot) {
                        put("snapshot_${e.reason}", 1)
                        putAll(e.counts)
                    }
                    signal.httpCode?.takeIf { it in 100..599 }?.let { put("http_$it", 1) }
                    if (signal.authentication) put("authentication", 1)
                }
                report(stage.failureCode, reasons)
                logcat(LogPriority.ERROR) { "Sync failed at ${stage.failureCode}: $category" }
                val snapshot = e as? eu.kanade.tachiyomi.data.sync.service.SyncSnapshotPolicy.InvalidSnapshot
                val snapshotCounts = snapshot?.counts.orEmpty()
                val details = when (snapshot?.reason) {
                    "ambiguous_history_chapter" -> "Неоднозначная история глав: ${snapshotCounts["ambiguous_history_titles"] ?: 0} тайтлов, ${snapshotCounts["ambiguous_history_rows"] ?: 0} записей"
                    "duplicate_chapter" -> "Повторяющиеся URL глав: ${snapshotCounts["duplicate_chapter_titles"] ?: 0} тайтлов, ${snapshotCounts["duplicate_chapter_rows"] ?: 0} повторов"
                    else -> "${stage.label} ($category)"
                }
                notifier.showSyncError("Синхронизация не завершена: $details")
                // A local snapshot failure has not applied remote data. Do not cancel an explicit chapter refresh.
                if (SyncWorkPolicy.canContinueLibraryUpdate(TAG_BEFORE_LIBRARY_UPDATE in tags, stage)) {
                    Result.success()
                } else {
                    Result.failure()
                }
            } finally {
                withContext(NonCancellable) {
                    try {
                        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)
                    } finally {
                        syncStatus.stop()
                    }
                }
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
        // KMK -->
        internal const val TAG_JOB = SyncWorkPolicy.TAG_JOB
        private const val TAG_AUTO = SyncWorkPolicy.TAG_AUTO
        private const val TAG_AUTO_NOW = SyncWorkPolicy.TAG_AUTO_NOW
        const val TAG_MANUAL = SyncWorkPolicy.TAG_MANUAL
        internal const val TAG_BEFORE_LIBRARY_UPDATE = SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE
        private const val REQUEST_REVISION = "sync_request_revision"
        internal fun selectionData(preferences: SyncPreferences) = workDataOf(REQUEST_REVISION to preferences.requestRevision())
        private val requestEpoch = AtomicLong()
        private val requestLock = Any()
        // KMK <--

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
                    .setInitialDelay(interval.toLong(), TimeUnit.MINUTES)
                    .addTag(TAG_JOB)
                    .addTag(TAG_AUTO)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                context.workManager.cancelUniqueWork(TAG_AUTO)
            }
            // Turning off the periodic interval is independent of reader/app triggers.
            // Turning off the service invalidates pending immediate trigger callbacks.
            if (!syncPreferences.isSyncEnabled()) {
                synchronized(requestLock) {
                    requestEpoch.incrementAndGet()
                    context.workManager.cancelUniqueWork(TAG_AUTO_NOW)
                }
            }
        }

        // KMK -->
        fun startNow(context: Context, manual: Boolean = false, onAlreadyRunning: (() -> Unit)? = null) {
            val preferences = Injekt.get<SyncPreferences>()
            if (!preferences.isSyncEnabled()) return
            val appContext = context.applicationContext
            val wm = appContext.workManager
            val epoch = requestEpoch.get()
            val generation = SyncConnectionGeneration.current()
            val selection = selectionData(preferences)
            val query = WorkQuery.Builder.fromTags(listOf(TAG_JOB, TAG_MANUAL))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            val running = wm.getWorkInfos(query)
            val direct = Executor { it.run() }
            running.addListener({
                try {
                    val hasRunning = running.get().isNotEmpty()
                    if (hasRunning && onAlreadyRunning != null) {
                        appContext.mainExecutor.execute {
                            if (requestEpoch.get() == epoch && SyncConnectionGeneration.current() == generation) {
                                onAlreadyRunning()
                            }
                        }
                    }
                    synchronized(requestLock) {
                        if (SyncWorkPolicy.canEnqueue(
                                epoch,
                                requestEpoch.get(),
                                generation,
                                SyncConnectionGeneration.current(),
                                Injekt.get<SyncPreferences>().isSyncEnabled(),
                                hasRunning,
                            )
                        ) {
                            val work = SyncWorkPolicy.immediate(manual)
                            val request = OneTimeWorkRequestBuilder<SyncDataJob>().apply {
                                setInputData(selection)
                                work.tags.forEach { addTag(it) }
                            }.build()
                            wm.enqueueUniqueWork(work.name, ExistingWorkPolicy.KEEP, request)
                        }
                    }
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Unable to enqueue sync trigger" }
                }
            }, direct)
            // KMK <--
        }

        fun stop(context: Context) {
            // Suppress callbacks from triggers requested before this stop, and
            // cancel queued immediate work. Do not cancel the periodic schedule
            // or a queued library-update chain just because a trigger was pending.
            val appContext = context.applicationContext
            val wm = appContext.workManager
            // KMK --> Immediate work is cancelled by its unique name. A delayed query by TAG_JOB
            // must not also cancel the next manual sync requested after Stop.
            val query = WorkQuery.Builder.fromTags(listOf(TAG_AUTO, TAG_BEFORE_LIBRARY_UPDATE))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            val running = synchronized(requestLock) {
                requestEpoch.incrementAndGet()
                wm.cancelUniqueWork(TAG_AUTO_NOW)
                wm.cancelUniqueWork(TAG_MANUAL)
                wm.getWorkInfos(query)
            }
            // KMK <--
            val direct = Executor { it.run() }
            // get() is called only after completion; no UI thread wait.
            running.addListener({
                try {
                    for (info in running.get()) {
                        // KMK -->
                        if (!SyncWorkPolicy.cancelRunningById(info.periodicityInfo != null, info.tags)) continue
                        // KMK <--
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
