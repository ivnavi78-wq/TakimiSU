package eu.kanade.tachiyomi.extension.installer

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import androidx.core.content.ContextCompat
import androidx.core.content.IntentSanitizer
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.util.system.confirmedInstallParams
import eu.kanade.tachiyomi.util.system.getParcelableExtraCompat
import eu.kanade.tachiyomi.util.system.getUriSize
import exh.log.xLogE
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

class PackageInstallerInstaller(private val service: Service) : Installer(service) {

    private val packageInstaller = service.packageManager.packageInstaller

    private val packageActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // KMK -->
            // Abandoning a committed session still reports it, after the queue has moved on
            val sessionId = activeSession?.second ?: return
            val reportedSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            if (reportedSessionId != -1 && reportedSessionId != sessionId) return
            // KMK <--
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // KMK -->
                    val userAction = intent.getParcelableExtraCompat<Intent>(Intent.EXTRA_INTENT)
                        ?.run {
                            val action = action ?: return@run null
                            if (getIntExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId) != sessionId) return@run null
                            IntentSanitizer.Builder()
                                .allowAction(action)
                                .allowExtra(PackageInstaller.EXTRA_SESSION_ID) { id -> id == sessionId }
                                .allowAnyComponent()
                                .allowPackage {
                                    // There is no way to check the actual installer name so allow all.
                                    true
                                }
                                .build()
                                .sanitizeByFiltering(this)
                        }
                    if (userAction == null) {
                        runCatching { packageInstaller.abandonSession(sessionId) }
                        continueQueue(InstallStep.Error)
                        return
                    }
                    try {
                        service.startActivity(userAction.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: RuntimeException) {
                        logcat(LogPriority.WARN, e) { "Cannot open the installer confirmation" }
                        runCatching { packageInstaller.abandonSession(sessionId) }
                        continueQueue(InstallStep.Error)
                    }
                    // KMK <--
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    continueQueue(InstallStep.Idle)
                }
                PackageInstaller.STATUS_SUCCESS -> continueQueue(InstallStep.Installed)
                else -> continueQueue(InstallStep.Error)
            }
        }
    }

    // KMK -->
    // Written wherever the queue runs and read by the receiver on the main thread
    @Volatile
    // KMK <--
    private var activeSession: Pair<Entry, Int>? = null

    override fun processEntry(entry: Entry) {
        super.processEntry(entry)
        activeSession = null
        try {
            // KMK -->
            val fileSize = requireNotNull(service.getUriSize(entry.uri)).also { require(it > 0) }
            val installParams = confirmedInstallParams().apply { setSize(fileSize) }
            val sessionId = packageInstaller.createSession(installParams)
            activeSession = entry to sessionId
            packageInstaller.openSession(sessionId).use { session ->
                requireNotNull(service.contentResolver.openInputStream(entry.uri)).use { input ->
                    session.openWrite(entry.downloadId.toString(), 0, fileSize).use { output ->
                        check(input.copyTo(output) == fileSize)
                        session.fsync(output)
                    }
                }
                service.contentResolver.delete(entry.uri, null, null)

                val intentSender = PendingIntent.getBroadcast(
                    service,
                    sessionId,
                    Intent(INSTALL_ACTION).setPackage(service.packageName),
                    PendingIntent.FLAG_MUTABLE,
                ).intentSender
                @SuppressLint("RequestInstallPackagesPolicy")
                session.commit(intentSender)
            }
            // KMK <--
        } catch (e: Exception) {
            xLogE("Failed to install extension ${entry.downloadId} ${entry.uri}", e)
            activeSession?.let { (_, sessionId) ->
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            continueQueue(InstallStep.Error)
        }
    }

    override fun cancelEntry(entry: Entry): Boolean {
        activeSession?.let { (activeEntry, sessionId) ->
            if (activeEntry == entry) {
                return try {
                    packageInstaller.abandonSession(sessionId)
                    false
                } catch (_: SecurityException) {
                    // Highly likely the session has succeeded
                    true
                }
            }
        }
        return true
    }

    override fun onDestroy() {
        service.unregisterReceiver(packageActionReceiver)
        super.onDestroy()
    }

    init {
        ContextCompat.registerReceiver(
            service,
            packageActionReceiver,
            IntentFilter(INSTALL_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }
}

private const val INSTALL_ACTION = "PackageInstallerInstaller.INSTALL_ACTION"
