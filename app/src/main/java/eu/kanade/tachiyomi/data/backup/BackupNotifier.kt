package eu.kanade.tachiyomi.data.backup

import android.content.Context
import androidx.core.app.NotificationCompat
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBrandBitmap
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.util.concurrent.TimeUnit

class BackupNotifier(private val context: Context) {

    private val preferences: SecurityPreferences by injectLazy()

    // KMK -->
    private val backupRestoreStatus: BackupRestoreStatus = Injekt.get()
    private val syncStatus: SyncStatus by injectLazy()
    // KMK <--

    private val notificationBitmap by lazy {
        context.notificationBrandBitmap()
    }

    private val progressNotificationBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS) {
            setSmallIcon(R.drawable.ic_takimisu_status)
            setLargeIcon(notificationBitmap)
            setAutoCancel(false)
            setOngoing(true)
            setOnlyAlertOnce(true)
        }
    }

    private val completeNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_BACKUP_RESTORE_COMPLETE,
    ) {
        setSmallIcon(R.drawable.ic_takimisu_status)
        setLargeIcon(notificationBitmap)

        setAutoCancel(false)
    }

    internal fun NotificationCompat.Builder.show(id: Int) {
        context.notify(id, build())
    }

    fun showBackupProgress(automatic: Boolean? = null): NotificationCompat.Builder {
        val builder = with(progressNotificationBuilder) {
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
        val message = "Библиотека и сопоставленные данные записаны. Не перенесено записей заморозки: $unconfirmedFrozenCount. Исходные записи сохранены на устройстве. Это частичная копия."
        with(completeNotificationBuilder) {
            setContentTitle("Резервная копия создана частично")
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            clearActions()
            setContentIntent(null)
            show(Notifications.ID_BACKUP_COMPLETE)
        }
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
        val builder = with(progressNotificationBuilder) {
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
                    NotificationReceiver.cancelRestorePendingBroadcast(context, notificationId)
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
    ) {
        val contentTitle = when {
            errorCount > 0 -> context.stringResource(MR.strings.restoring_backup_error)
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
            setContentText(
                context.pluralStringResource(
                    MR.plurals.restore_completed_message,
                    errorCount,
                    timeString,
                    errorCount,
                ),
            )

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
