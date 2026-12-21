package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import eu.kanade.tachiyomi.util.system.getParcelableExtraCompat
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.kmk.KMR

// KMK -->
class AppUpdateBroadcast : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notifier = AppUpdateNotifier(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            notifier.onInstallFinished()
            return
        }
        if (intent.action != AppUpdateDownloadJob.PACKAGE_INSTALLED_ACTION) return

        val title = intent.getStringExtra(AppUpdateDownloadJob.EXTRA_DOWNLOAD_TITLE)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtraCompat<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) {
                    notifier.onInstallError(title)
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // A user-requested download may have finished after the reader went into the background.
                // In that case a tap resumes the same system session, never a separate APK install.
                if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    if (runCatching { context.startActivity(confirm) }.isFailure) {
                        notifier.onInstallError(title)
                    }
                } else {
                    val pending = PendingIntent.getActivity(
                        context,
                        intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0),
                        confirm,
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    notifier.promptInstall(pending, title)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> notifier.onInstallFinished()
            PackageInstaller.STATUS_FAILURE_ABORTED -> notifier.cancelInstallNotification()
            else -> {
                context.toast(KMR.strings.could_not_install_update)
                notifier.onInstallError(title)
            }
        }
    }
}
// KMK <--
