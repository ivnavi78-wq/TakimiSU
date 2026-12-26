package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkerParameters
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.confirmedInstallParams
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.source.ExhPreferences
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import logcat.LogPriority
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.release.service.AppUpdatePolicy
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

class AppUpdateDownloadJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val notifier = AppUpdateNotifier(context)
    private val network: NetworkHelper by injectLazy()

    override suspend fun doWork(): Result {
        // KMK -->
        // Old work without an explicit mode may only post a notification.
        val scheduled = inputData.getBoolean(SCHEDULED_RUN, true)
        if (scheduled) {
            val restrictions = Injekt.get<ExhPreferences>().appShouldAutoUpdate().get()
            if (AppUpdatePolicy.DISABLE_AUTO_DOWNLOAD in restrictions || !context.packageManager.canRequestPackageInstalls()) {
                return Result.failure()
            }
        }

        val update = PublishedUpdate.parse(
            repository = GITHUB_REPO,
            tag = inputData.getString(EXTRA_DOWNLOAD_TITLE),
            url = inputData.getString(EXTRA_DOWNLOAD_URL),
            digest = inputData.getString(EXTRA_ASSET_DIGEST),
            devChannel = BuildConfig.BUILD_TYPE == "devRelease",
        )
        if (update == null) {
            // Queued work from older builds has no pinned digest. A new release check is required.
            notifier.onDownloadError(null, context.stringResource(KMR.strings.takimi_apk_verification_failed))
            return Result.failure()
        }
        // KMK <--

        if (!workerMutex.tryLock()) return Result.retry()
        try {
            setForegroundSafely()
            notifier.cancelInstallNotification()
            // KMK -->
            return withIOContext { downloadApk(update, scheduled) }
            // KMK <--
        } finally {
            workerMutex.unlock()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_APP_UPDATER,
            notifier.onDownloadStarted().build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    // KMK -->
    private suspend fun downloadApk(update: PublishedUpdate, scheduled: Boolean): Result = coroutineScope {
        val title = update.title
        // KMK <--
        // Show notification download starting.
        with(notifier) {
            onDownloadStarted(title)
                // KMK -->
                .show()
            // KMK <--
        }

        val progressListener = object : ProgressListener {
            // KMK -->
            // Total size of the downloading file, should be set when starting and kept over retries
            var totalSize = 0L
            // KMK <--

            // Progress of the download
            var savedProgress = 0

            // Keep track of the last notification sent to avoid posting too many.
            var lastTick = 0L

            override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
                // KMK -->
                val downloadedSize: Long
                if (totalSize == 0L) {
                    totalSize = contentLength
                    downloadedSize = bytesRead
                } else {
                    downloadedSize = totalSize - contentLength + bytesRead
                }
                // KMK <--
                if (totalSize <= 0L) return
                val progress = (100 * (downloadedSize.toDouble() / totalSize)).toInt().coerceIn(0, 100)
                val currentTime = SystemClock.elapsedRealtime()
                if (progress > savedProgress && currentTime - 200 > lastTick) {
                    savedProgress = progress
                    lastTick = currentTime
                    notifier.onProgressChange(progress)
                }
            }
        }

        // KMK -->
        var downloaded = false
        var handingOff = false
        try {
            deliverAppUpdate(
                cacheDir = context.cacheDir,
                scheduled = scheduled,
                download = {
                    network.downloadFileWithResumeCancellable(update.url, it, progressListener)
                    downloaded = true
                },
                verify = { file ->
                    validateUpdateApk(file, update)
                    if (scheduled) {
                        update.verify(file)
                        Injekt.get<BasePreferences>().lastVerifiedUpdate().set(update.receipt)
                    }
                    if (isStopped) throw CancellationException("Update worker stopped")
                    notifier.cancel()
                },
                notifyReady = { file ->
                    handingOff = true
                    notifier.promptInstall(file.getUriCompat(context), title)
                },
                requestConfirmation = { file ->
                    handingOff = true
                    startInstalling(file, update)
                },
            )
            Result.success()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR) { "App update stopped: ${e.javaClass.simpleName}" }
            val shouldCancel = e is CancellationException ||
                isStopped ||
                (e is StreamResetException && e.errorCode == ErrorCode.CANCEL)
            if (shouldCancel) {
                notifier.cancel()
                if (e is CancellationException) throw e
                if (isStopped) throw CancellationException("Update worker stopped")
                Result.failure()
            } else if (e is UpdateDigestMismatch || (downloaded && !handingOff)) {
                notifier.onDownloadError(null, context.stringResource(KMR.strings.takimi_apk_verification_failed))
                Result.failure()
            } else if (handingOff) {
                notifier.onInstallError(title)
                Result.failure()
            } else {
                // Network exceptions may include an expiring signed redirect URL.
                notifier.onDownloadError(update)
                Result.failure()
            }
        }
        // KMK <--
    }

    // KMK -->
    private fun validateUpdateApk(file: File, update: PublishedUpdate) {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: error("Invalid update APK")
        val installed = pm.getPackageInfo(context.packageName, flags)
        check(candidate.packageName == context.packageName) { "Update package does not match installed application" }
        check(candidate.longVersionCode > installed.longVersionCode) { "Update version code is not newer" }
        check(update.matchesVersion(candidate.longVersionCode)) { "APK version does not match selected release" }

        fun signerSet(info: PackageInfo): Set<android.content.pm.Signature> =
            info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val currentSigners = signerSet(installed)
        val updateSigners = signerSet(candidate)
        check(currentSigners.isNotEmpty() && updateSigners == currentSigners) {
            "Update signing certificate does not match installed application"
        }
    }

    private suspend fun startInstalling(file: File, update: PublishedUpdate) {
        val packageInstaller = context.packageManager.packageInstaller
        var createdSessionId: Int? = null
        var committed = false
        try {
            val installParams = confirmedInstallParams().apply {
                setAppPackageName(context.packageName)
                setSize(file.length())
            }
            val sessionId = packageInstaller.createSession(installParams)
            createdSessionId = sessionId
            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite("package", 0, file.length()).use { packageInSession ->
                    // Hash exactly the bytes written into this session before allowing commit.
                    update.verify(file, packageInSession)
                    session.fsync(packageInSession)
                }
                Injekt.get<BasePreferences>().lastVerifiedUpdate().set(update.receipt)

                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (isStopped) throw CancellationException("Update worker stopped")
                val newIntent = Intent(context, AppUpdateBroadcast::class.java)
                    .setAction(PACKAGE_INSTALLED_ACTION)
                    .putExtra(EXTRA_DOWNLOAD_TITLE, update.title)

                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    newIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pendingIntent.intentSender)
                committed = true
            }
        } finally {
            if (!committed) {
                createdSessionId?.let { sessionId ->
                    runCatching { packageInstaller.abandonSession(sessionId) }
                        .onFailure { logcat(LogPriority.ERROR) { "Failed to abandon APK installation session: ${it.javaClass.simpleName}" } }
                }
            }
        }
    }
    // KMK <--

    companion object {
        private val workerMutex = Mutex()
        private const val TAG = "AppUpdateDownload"

        // KMK -->
        const val PACKAGE_INSTALLED_ACTION =
            "${BuildConfig.APPLICATION_ID}.SESSION_SELF_API_PACKAGE_INSTALLED"
        private const val SCHEDULED_RUN = "scheduled_run"
        const val EXTRA_ASSET_DIGEST = "ASSET_DIGEST"
        // KMK <--

        const val EXTRA_DOWNLOAD_URL = "DOWNLOAD_URL"
        const val EXTRA_DOWNLOAD_TITLE = "DOWNLOAD_TITLE"

        fun start(
            context: Context,
            url: String,
            // KMK -->
            title: String?,
            assetDigest: String?,
            scheduled: Boolean = false,
            // KMK <--
        ) {
            // KMK -->
            val data = Data.Builder()
                .putBoolean(SCHEDULED_RUN, scheduled)
                .putString(EXTRA_ASSET_DIGEST, assetDigest)
            // KMK <--
            data.putString(EXTRA_DOWNLOAD_URL, url)
            data.putString(EXTRA_DOWNLOAD_TITLE, title)
            val request = OneTimeWorkRequestBuilder<AppUpdateDownloadJob>()
                .addTag(TAG)
                .apply {
                    // KMK -->
                    if (scheduled) {
                        val restrictions = Injekt.get<ExhPreferences>().appShouldAutoUpdate().get()
                        val networkType = if (AppUpdatePolicy.DEVICE_NETWORK_NOT_METERED in restrictions) {
                            NetworkType.UNMETERED
                        } else {
                            NetworkType.CONNECTED
                        }
                        val networkRequestBuilder = NetworkRequest.Builder()
                        if (AppUpdatePolicy.DEVICE_ONLY_ON_WIFI in restrictions) {
                            networkRequestBuilder.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        }
                        if (AppUpdatePolicy.DEVICE_NETWORK_NOT_METERED in restrictions) {
                            networkRequestBuilder.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                        }
                        val constraints = Constraints.Builder()
                            // Keep the fallback NetworkType consistent with the requested constraints.
                            .setRequiredNetworkRequest(networkRequestBuilder.build(), networkType)
                            .setRequiresCharging(AppUpdatePolicy.DEVICE_CHARGING in restrictions)
                            .setRequiresBatteryNotLow(true)
                            .build()

                        setConstraints(constraints)
                        setInitialDelay(10, TimeUnit.MINUTES)
                        setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    } else {
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        // KMK <--
                        setConstraints(
                            Constraints(
                                requiredNetworkType = NetworkType.CONNECTED,
                            ),
                        )
                    }
                    setInputData(data.build())
                }
                .build()

            // KMK -->
            val policy = if (scheduled) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            context.workManager.enqueueUniqueWork(TAG, policy, request)
            // KMK <--
        }

        fun stop(context: Context) {
            context.workManager.cancelUniqueWork(TAG)
        }
    }
}
