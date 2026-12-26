package eu.kanade.tachiyomi.data.updater

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.release.model.Release
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR

internal class AppUpdateNotifier(private val context: Context) {

    private val notificationBuilder = context.notificationBuilder(Notifications.CHANNEL_APP_UPDATE)

    /**
     * Call to show notification.
     *
     * @param id id of the notification channel.
     */
    internal fun NotificationCompat.Builder.show(id: Int = Notifications.ID_APP_UPDATER) {
        context.notify(id, build())
    }

    fun cancel() {
        NotificationReceiver.dismissNotification(context, Notifications.ID_APP_UPDATER)
    }

    /**
     * Create a notification to prompt user there is new update, with action to:
     * - Download update [AppUpdateDownloadJob.start]
     * - Show Github's release notes
     */
    fun promptUpdate(release: Release) {
        val updateIntent = NotificationReceiver.downloadAppUpdatePendingBroadcast(
            context,
            release.downloadLink,
            release.version,
            // KMK -->
            release.assetDigest,
            // KMK <--
        )

        val releaseIntent = Intent(Intent.ACTION_VIEW, release.releaseLink.toUri()).run {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            PendingIntent.getActivity(
                context,
                release.hashCode(),
                this,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        with(notificationBuilder) {
            setContentTitle(context.stringResource(MR.strings.update_check_notification_update_available))
            // KMK -->
            setContentText("${release.version} · ${release.downloadLink.substringAfterLast('/')}")
            // KMK <--

            setContentIntent(updateIntent)

            clearActions()
            addAction(
                android.R.drawable.stat_sys_download_done,
                context.stringResource(MR.strings.action_download),
                updateIntent,
            )
            addAction(
                R.drawable.ic_info_24dp,
                context.stringResource(MR.strings.whats_new),
                releaseIntent,
            )
        }
        notificationBuilder.show()
    }

    /**
     * Call when apk download starts.
     *
     * @param title tile of notification.
     */
    fun onDownloadStarted(title: String? = null): NotificationCompat.Builder {
        with(notificationBuilder) {
            title?.let { setContentTitle(title) }
            setContentText(context.stringResource(MR.strings.update_check_notification_download_in_progress))

            setOngoing(true)

            clearActions()
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel),
                NotificationReceiver.cancelDownloadAppUpdatePendingBroadcast(context),
            )
        }

        // KMK -->
        // Avoid calling show() before returning builder for ForegroundInfo.
        // Calling show() here can cause duplicate notifications, as setForegroundSafely will display the notification using the returned builder.
        // notificationBuilder.show()
        // KMK <--

        return notificationBuilder
    }

    /**
     * Call when apk download progress changes.
     *
     * @param progress progress of download (xx%/100).
     */
    fun onProgressChange(progress: Int) {
        with(notificationBuilder) {
            setProgress(100, progress, false)
            setOnlyAlertOnce(true)
        }
        notificationBuilder.show()
    }

    // KMK -->
    fun promptInstall(uri: Uri, title: String) {
        promptInstall(NotificationHandler.installApkPendingActivity(context, uri), title)
    }

    fun promptInstall(installIntent: PendingIntent, title: String?) {
        with(notificationBuilder) {
            title?.let { setContentTitle(title) }
            setContentText(context.stringResource(MR.strings.update_check_notification_download_complete))

            setOnlyAlertOnce(false)
            setProgress(0, 0, false)
            setContentIntent(installIntent)
            setOngoing(false)
            setAutoCancel(true)

            clearActions()
            addAction(
                R.drawable.ic_system_update_alt_white_24dp,
                context.stringResource(MR.strings.action_install),
                installIntent,
            )
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel),
                NotificationReceiver.dismissNotificationPendingBroadcast(context, Notifications.ID_APP_UPDATE_PROMPT),
            )
        }
        notificationBuilder.show(Notifications.ID_APP_UPDATE_PROMPT)
    }
    // KMK <--

    // KMK -->
    fun onDownloadError(retry: PublishedUpdate?, error: String? = null) {
        with(notificationBuilder) {
            val message = context.stringResource(MR.strings.update_check_notification_download_error)
            setContentText(if (error.isNullOrBlank()) message else "$message · $error")
            setStyle(NotificationCompat.BigTextStyle().bigText(error ?: message))
            setOnlyAlertOnce(false)
            setOngoing(false)
            setProgress(0, 0, false)
            clearActions()
            if (retry != null) {
                addAction(
                    R.drawable.ic_refresh_24dp,
                    context.stringResource(MR.strings.action_retry),
                    NotificationReceiver.downloadAppUpdatePendingBroadcast(
                        context,
                        retry.url,
                        retry.tag,
                        retry.digest,
                    ),
                )
            }
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel),
                NotificationReceiver.dismissNotificationPendingBroadcast(context, Notifications.ID_APP_UPDATE_ERROR),
            )
        }
        notificationBuilder.show(Notifications.ID_APP_UPDATE_ERROR)
    }

    fun onInstallFinished() {
        cancelInstallNotification()
        with(notificationBuilder) {
            setContentTitle(context.stringResource(KMR.strings.update_completed))
            setContentText(context.stringResource(MR.strings.updated_version, BuildConfig.VERSION_NAME))

            setAutoCancel(true)
            setOngoing(false)
            setProgress(0, 0, false)
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                context.packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            setContentIntent(pendingIntent)
            clearActions()
            addAction(
                R.drawable.ic_launch,
                context.stringResource(KMR.strings.open),
                pendingIntent,
            )
            addReleasePageAction()
            show(Notifications.ID_APP_INSTALLED)
        }
    }

    private fun NotificationCompat.Builder.addReleasePageAction() {
        releasePageUrl?.let { releaseUrl ->
            val releaseIntent = Intent(Intent.ACTION_VIEW, releaseUrl.toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            addAction(
                R.drawable.ic_info_24dp,
                context.stringResource(KMR.strings.release_page),
                PendingIntent.getActivity(
                    context,
                    releaseUrl.hashCode(),
                    releaseIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    fun onInstallError(title: String?) {
        // A blocked or failed session is terminal. Never offer a second installer.
        cancelInstallNotification()
        with(notificationBuilder) {
            title?.let { setContentTitle(title) }
            setContentText(context.stringResource(KMR.strings.could_not_install_update))
            setOnlyAlertOnce(false)
            setOngoing(false)
            setProgress(0, 0, false)
            clearActions()
            show(Notifications.ID_APP_UPDATE_ERROR)
        }
    }

    fun cancelInstallNotification() {
        NotificationReceiver.dismissNotification(context, Notifications.ID_APP_UPDATE_ERROR)
        NotificationReceiver.dismissNotification(context, Notifications.ID_APP_INSTALL)
        NotificationReceiver.dismissNotification(context, Notifications.ID_APP_UPDATE_PROMPT)
    }

    companion object {
        var releasePageUrl: String? = null
    }
    // KMK <--
}
