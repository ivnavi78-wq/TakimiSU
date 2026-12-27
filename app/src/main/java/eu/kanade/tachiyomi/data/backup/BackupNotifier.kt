package eu.kanade.tachiyomi.data.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.util.concurrent.TimeUnit

class BackupNotifier(
    private val context: Context,
    // KMK --> A stale action may only cancel the worker which created it.
    private val restoreId: java.util.UUID? = null,
    // KMK <--
) {

    private val preferences: SecurityPreferences by injectLazy()

    // KMK -->
    private val backupRestoreStatus: BackupRestoreStatus = Injekt.get()
    private val syncStatus: SyncStatus by injectLazy()
    // KMK <--

    private fun progressNotificationBuilder() =
        context.notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS) {
            setAutoCancel(false)
            setOngoing(true)
            setOnlyAlertOnce(true)
        }

    private val completeNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_BACKUP_RESTORE_COMPLETE,
    ) {

        setAutoCancel(false)
    }

    internal fun NotificationCompat.Builder.show(id: Int) {
        context.notify(id, build())
    }

    fun showBackupProgress(automatic: Boolean? = null): NotificationCompat.Builder {
        val builder = with(progressNotificationBuilder()) {
            setContentTitle(context.stringResource(MR.strings.creating_backup))
            automatic?.let { setContentText(if (it) "Автоматически · по расписанию" else "Вручную") }

            setProgress(0, 0, true)
        }

        // KMK -->
        // Avoid calling show() before returning builder for ForegroundInfo.
        // Calling show() here can cause duplicate notifications, as setForegroundSafely will display the notification using the returned builder.
        // builder.show(Notifications.ID_BACKUP_PROGRESS)
        // KMK <--

        return builder
    }

    fun showBackupError(error: String?) {
        context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.stringResource(MR.strings.creating_backup_error))
            setContentText(error)
            setStyle(NotificationCompat.BigTextStyle().bigText(error))
            clearActions()
            setContentIntent(null)

            show(Notifications.ID_BACKUP_COMPLETE)
        }
    }

    fun showPartialBackup(unconfirmedFrozenCount: Int) {
        context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)
        // KMK -->
        val message = context.stringResource(KMR.strings.takimi_backup_partial_freeze, unconfirmedFrozenCount)
        val review = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                action = MainActivity.INTENT_REVIEW_FROZEN_BACKUP
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        with(completeNotificationBuilder) {
            setContentTitle(context.stringResource(KMR.strings.takimi_backup_partial_status))
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            clearActions()
            setContentIntent(review)
            setAutoCancel(true)
            addAction(0, context.stringResource(KMR.strings.takimi_freeze_check_action), review)
            show(Notifications.ID_BACKUP_COMPLETE)
        }
        // KMK <--
    }

    fun showBackupComplete(file: UniFile) {
        context.cancelNotification(Notifications.ID_BACKUP_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.stringResource(MR.strings.backup_created))
            setContentText(file.displayablePath)
            setStyle(null)
            setContentIntent(null)

            clearActions()
            addAction(
                R.drawable.ic_share_24dp,
                context.stringResource(MR.strings.action_share),
                NotificationReceiver.shareBackupPendingActivity(context, file.uri),
            )

            show(Notifications.ID_BACKUP_COMPLETE)
        }
    }

    suspend fun showRestoreProgress(
        content: String = "",
        progress: Int = 0,
        maxAmount: Int = 100,
        sync: Boolean = false,
        notificationId: Int = Notifications.ID_RESTORE_PROGRESS,
    ): NotificationCompat.Builder {
        val builder = with(progressNotificationBuilder()) {
            val contentTitle = if (sync) {
                context.stringResource(MR.strings.syncing_library)
            } else {
                context.stringResource(MR.strings.restoring_backup)
            }
            setContentTitle(contentTitle)

            if (!preferences.hideNotificationContent().get()) {
                setContentText(content)
            }

            setProgress(maxAmount, progress, false)
            setOnlyAlertOnce(true)
            // KMK -->
            val fraction = if (maxAmount > 0) (progress.toFloat() / maxAmount).coerceIn(0f, 1f) else 0f
            if (notificationId == Notifications.ID_SYNC_PROGRESS) {
                syncStatus.updateProgress(fraction)
            } else {
                backupRestoreStatus.updateProgress(fraction)
            }
            // KMK <--

            clearActions()
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel),
                if (notificationId == Notifications.ID_SYNC_PROGRESS) {
                    NotificationReceiver.cancelSyncPendingBroadcast(context, notificationId)
                } else {
                    // KMK -->
                    restoreId?.let { androidx.work.WorkManager.getInstance(context).createCancelPendingIntent(it) }
                        ?: NotificationReceiver.cancelRestorePendingBroadcast(context, notificationId)
                    // KMK <--
                },
            )
        }

        // KMK -->
        // Avoid calling show() before returning builder for ForegroundInfo.
        // Calling show() here can cause duplicate notifications, as setForegroundSafely will display the notification using the returned builder.
        // builder.show(Notifications.ID_RESTORE_PROGRESS)
        // KMK <--

        return builder
    }

    fun showRestoreError(error: String?) {
        context.cancelNotification(Notifications.ID_RESTORE_PROGRESS)

        with(completeNotificationBuilder) {
            // KMK -->
            clearActions()
            setContentIntent(null)
            setOnlyAlertOnce(true)
            // KMK <--
            setContentTitle(context.stringResource(MR.strings.restoring_backup_error))
            setContentText(error)

            show(Notifications.ID_RESTORE_COMPLETE)
        }
    }

    fun showRestoreComplete(
        time: Long,
        errorCount: Int,
        path: String?,
        file: String?,
        sync: Boolean,
        progressNotificationId: Int = Notifications.ID_RESTORE_PROGRESS,
        // KMK -->
        omittedFrozen: Int = 0,
        // KMK <--
    ) {
        val contentTitle = when {
            errorCount > 0 -> context.stringResource(MR.strings.restoring_backup_error)
            // KMK -->
            omittedFrozen > 0 -> context.stringResource(KMR.strings.takimi_restore_partial_title)
            // KMK <--
            sync -> context.stringResource(MR.strings.library_sync_complete)
            else -> context.stringResource(MR.strings.restore_completed)
        }

        context.cancelNotification(progressNotificationId)

        val timeString = context.stringResource(
            MR.strings.restore_duration,
            TimeUnit.MILLISECONDS.toMinutes(time),
            TimeUnit.MILLISECONDS.toSeconds(time) - TimeUnit.MINUTES.toSeconds(
                TimeUnit.MILLISECONDS.toMinutes(time),
            ),
        )

        with(completeNotificationBuilder) {
            setContentTitle(contentTitle)
            // KMK -->
            setOnlyAlertOnce(true)
            setContentIntent(null)
            val summary = context.pluralStringResource(
                MR.plurals.restore_completed_message,
                errorCount,
                timeString,
                errorCount,
            )
            val message = if (omittedFrozen > 0) {
                summary + "\n" + context.stringResource(KMR.strings.takimi_restore_omitted_freeze, omittedFrozen)
            } else {
                summary
            }
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            // KMK <--

            clearActions()
            if (errorCount > 0 && !path.isNullOrEmpty() && !file.isNullOrEmpty()) {
                val destFile = File(path, file)
                val uri = destFile.getUriCompat(context)

                val errorLogIntent = NotificationReceiver.openErrorLogPendingActivity(context, uri)
                setContentIntent(errorLogIntent)
                addAction(
                    R.drawable.ic_folder_24dp,
                    context.stringResource(MR.strings.action_show_errors),
                    errorLogIntent,
                )
            }

            show(Notifications.ID_RESTORE_COMPLETE)
        }
    }
}
