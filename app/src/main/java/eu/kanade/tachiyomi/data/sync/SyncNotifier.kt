package eu.kanade.tachiyomi.data.sync

import android.content.Context
import androidx.core.app.NotificationCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBrandBitmap
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

class SyncNotifier(private val context: Context) {

    private val preferences: SecurityPreferences by injectLazy()

    // KMK -->
    private val syncStatus: SyncStatus = Injekt.get()
    // KMK <--

    private val notificationBitmap by lazy { context.notificationBrandBitmap() }

    private val progressNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_SYNC_LIBRARY,
    ) {
        setSmallIcon(R.drawable.ic_takimisu_status)

        setAutoCancel(false)
        setOngoing(true)
        setOnlyAlertOnce(true)
    }

    private val completeNotificationBuilder = context.notificationBuilder(
        Notifications.CHANNEL_SYNC_LIBRARY,
    ) {
        setSmallIcon(R.drawable.ic_takimisu_status)
        setLargeIcon(notificationBitmap)

        setAutoCancel(false)
    }

    private fun NotificationCompat.Builder.show(id: Int) {
        context.notify(id, build())
    }

    suspend fun showSyncProgress(
        content: String = "",
        progress: Int = 0,
        maxAmount: Int = 100,
    ): NotificationCompat.Builder {
        val builder = with(progressNotificationBuilder) {
            setContentTitle(context.getString(R.string.syncing_library))

            setContentText(content.takeUnless { preferences.hideNotificationContent().get() })

            setProgress(maxAmount, progress, true)
            setOnlyAlertOnce(true)
            // KMK -->
            syncStatus.updateProgress(if (maxAmount > 0) (progress.toFloat() / maxAmount).coerceIn(0f, 1f) else 0f)
            // KMK <--

            clearActions()
            addAction(
                R.drawable.ic_close_24dp,
                context.getString(R.string.action_cancel),
                NotificationReceiver.cancelSyncPendingBroadcast(context, Notifications.ID_SYNC_PROGRESS),
            )
        }

        // KMK -->
        // Avoid calling show() before returning builder for ForegroundInfo.
        // Calling show() here can cause duplicate notifications, as setForegroundSafely will display the notification using the returned builder.
        // builder.show(Notifications.ID_SYNC_PROGRESS)
        // KMK <--

        return builder
    }

    fun showSyncError(error: String?) {
        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.getString(R.string.sync_error))
            val visibleError = error.takeUnless { preferences.hideNotificationContent().get() }
            setContentText(visibleError)
            setStyle(visibleError?.let { NotificationCompat.BigTextStyle().bigText(it) })

            show(Notifications.ID_SYNC_COMPLETE)
        }
    }

    fun showSyncSuccess(message: String? = null) {
        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.getString(R.string.sync_complete))
            setContentText(message.takeUnless { preferences.hideNotificationContent().get() })
            setStyle(null)

            show(Notifications.ID_SYNC_COMPLETE)
        }
    }

    // KMK -->
    fun showSyncPartial(deferredHistoryRows: Int) {
        context.cancelNotification(Notifications.ID_SYNC_PROGRESS)

        with(completeNotificationBuilder) {
            setContentTitle(context.stringResource(KMR.strings.takimi_sync_partial_title))
            val message = context.stringResource(KMR.strings.takimi_sync_history_deferred, deferredHistoryRows)
                .takeUnless { preferences.hideNotificationContent().get() }
            setContentText(message)
            setStyle(message?.let { NotificationCompat.BigTextStyle().bigText(it) })

            show(Notifications.ID_SYNC_COMPLETE)
        }
    }
    // KMK <--
}
