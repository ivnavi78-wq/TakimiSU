package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.content.ContextCompat
import androidx.lifecycle.asFlow
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.NetworkState
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.networkStateFlow
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * This worker is used to manage the downloader. The system can decide to stop the worker, in
 * which case the downloader is also stopped. It's also stopped while there's no network available.
 */
class DownloadJob(private val context: Context, workerParams: WorkerParameters) : CoroutineWorker(context, workerParams) {

    private val downloadManager: DownloadManager = Injekt.get()
    private val downloadPreferences: DownloadPreferences = Injekt.get()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = applicationContext.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(applicationContext.getString(R.string.download_notifier_downloader_title))

            setColor(ContextCompat.getColor(applicationContext, R.color.ic_launcher))
        }.build()
        return ForegroundInfo(
            Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    override suspend fun doWork(): Result = TakimiTimings.measureWorker(
        TakimiTimings.Metric.DOWNLOAD_WORKER,
    ) {
        runMeasuredWork()
    }

    private suspend fun runMeasuredWork(): Result {
        if (!workerMutex.tryLock()) return Result.retry()
        try {
            // KMK -->
            // WorkManager can resume before DownloadStore finishes restoring the persisted queue.
            if (!downloadManager.awaitQueueRestoration()) return Result.failure()
            // KMK <--
            if (downloadManager.queueState.value.isEmpty()) return Result.success()
            val blocked = networkWarning(applicationContext.activeNetworkState(), downloadPreferences.downloadOnlyOverWifi().get())
            if (blocked != null) {
                downloadManager.downloaderStop(applicationContext.getString(blocked))
                return Result.retry()
            }
            if (!downloadManager.downloaderStart()) return Result.failure()

            return try {
                setForegroundSafely()
                coroutineScope {
                    val warning = java.util.concurrent.atomic.AtomicReference<Int?>(null)
                    val observer = launch {
                        combine(
                            applicationContext.networkStateFlow(),
                            downloadPreferences.downloadOnlyOverWifi().changes(),
                            ::networkWarning,
                        ).collect { warning.set(it) }
                    }
                    try {
                        while (isActive && !isStopped && downloadManager.isRunning && warning.get() == null) delay(250L)
                        val reason = warning.get()
                        // KMK -->
                        if (reason != null) {
                            downloadManager.downloaderStop(applicationContext.getString(reason))
                            Result.retry()
                        } else if (downloadManager.queueState.value.any { it.status == Download.State.ERROR }) {
                            Result.failure()
                        } else {
                            Result.success()
                        }
                        // KMK <--
                    } finally {
                        observer.cancel()
                    }
                }
            } finally {
                // WorkManager owns retries after a system constraint change. The user's pause cancels unique work.
                if (downloadManager.isRunning) downloadManager.pauseWorkerDownloads()
            }
        } finally {
            workerMutex.unlock()
        }
    }

    private fun networkWarning(state: NetworkState, requireWifi: Boolean): Int? = when {
        !state.isOnline -> R.string.download_notifier_no_network
        requireWifi && !state.isWifi -> R.string.download_notifier_text_only_wifi
        else -> null
    }

    companion object {
        private val workerMutex = Mutex()
        private const val TAG = "Downloader"

        // KMK -->
        fun start(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
            val request = OneTimeWorkRequestBuilder<DownloadJob>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(TAG, policy, request)
        }
        // KMK <--

        fun stop(context: Context) {
            WorkManager.getInstance(context)
                .cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context): Boolean {
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(TAG)
                .get()
                .let { list -> list.count { it.state == WorkInfo.State.RUNNING } == 1 }
        }

        fun isRunningFlow(context: Context): Flow<Boolean> {
            return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWorkLiveData(TAG)
                .asFlow()
                .map { list -> list.count { it.state == WorkInfo.State.RUNNING } == 1 }
        }
    }
}
