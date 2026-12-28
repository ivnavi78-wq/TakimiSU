package eu.kanade.domain.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID

class SyncPreferences(
    private val preferenceStore: PreferenceStore,
    private val driveCredentialStore: DriveCredentialStore? = null,
    private val secretStore: SyncSecretStore? = null,
    // KMK -->
    internal val driveConfigured: Boolean = BuildConfig.GOOGLE_DRIVE_CONFIGURED,
    // KMK <--
) {
    // KMK -->
    // Persist an opaque generation, never the connection or a digest of its secrets, in one-time work.
    private fun connectionRevision() = preferenceStore.getString(Preference.appStateKey("sync_request_revision"), "initial")
    internal fun requestRevision(): String = connectionRevision().get()

    internal fun invalidateQueuedSync() {
        connectionRevision().set(UUID.randomUUID().toString())
    }

    private fun changeConnection(write: () -> Unit) = GoogleDriveService.withConnectionLock {
        SyncConnectionGeneration.invalidate()
        try {
            invalidateQueuedSync()
            write()
        } finally {
            SyncConnectionGeneration.invalidate()
        }
    }

    private fun <T> connectionPreference(preference: Preference<T>): Preference<T> =
        object : Preference<T> by preference {
            override fun set(value: T) = changeConnection { preference.set(value) }
            override fun delete() = changeConnection { preference.delete() }
        }
    // KMK <--

    fun clientHost() = connectionPreference(preferenceStore.getString("connection_sync_client_host", "https://sync.tachiyomi.org"))
    fun clientAPIKey() = connectionPreference(
        secretStore?.preference(preferenceStore, SyncSecretStore.API_KEY)
            ?: preferenceStore.getString(SyncSecretStore.API_KEY, ""),
    )
    fun lastSyncTimestamp() = preferenceStore.getLong(Preference.appStateKey("last_sync_timestamp"), 0L)

    fun lastSyncEtag() = preferenceStore.getString("sync_etag", "")

    fun syncInterval() = preferenceStore.getInt("sync_interval", 0)
    fun syncService() = connectionPreference(preferenceStore.getInt("sync_service", 0))

    // KMK -->
    fun webDavUrl() = connectionPreference(preferenceStore.getString("connection_webdav_url", ""))
    fun webDavUsername() = connectionPreference(preferenceStore.getString("connection_webdav_username", ""))
    fun webDavPassword() = connectionPreference(
        secretStore?.preference(preferenceStore, SyncSecretStore.DAV_PASSWORD)
            ?: preferenceStore.getString(SyncSecretStore.DAV_PASSWORD, ""),
    )
    fun webDavFolder() = connectionPreference(preferenceStore.getString("connection_webdav_folder", "komikku"))

    internal fun migrateConnectionSecrets(service: Int) {
        when (SyncManager.SyncService.fromInt(service)) {
            SyncManager.SyncService.SYNCYOMI -> secretStore?.migrate(SyncSecretStore.API_KEY)
            SyncManager.SyncService.WEB_DAV -> secretStore?.migrate(SyncSecretStore.DAV_PASSWORD)
            else -> Unit
        }
    }

    // Called only for explicitly private manual backup; preserve the legacy portable format.
    internal fun exportConnectionSecrets(): Map<String, String> =
        listOf(clientAPIKey(), webDavPassword()).filter { it.isSet() }.associate { it.key() to it.get() }

    // Keep the generation change, commit and any rollback inseparable from Drive credential publication.
    internal fun restoreConnection(values: Map<String, String>, service: Int?) = GoogleDriveService.withConnectionLock {
        SyncConnectionGeneration.invalidate()
        try {
            checkNotNull(secretStore).restoreConnection(values, service, connectionRevision().key() to UUID.randomUUID().toString())
        } finally {
            SyncConnectionGeneration.invalidate()
        }
    }
    // KMK <--

    fun googleDriveAccessToken() = driveCredentialStore?.preference(preferenceStore, access = true)
        ?: preferenceStore.getString(DriveCredentialStore.ACCESS, "")

    fun googleDriveRefreshToken() = driveCredentialStore?.preference(preferenceStore, access = false)
        ?: preferenceStore.getString(DriveCredentialStore.REFRESH, "")

    internal fun persistGoogleDriveTokens(access: String, refresh: String) =
        checkNotNull(driveCredentialStore).write(DriveTokens(access, refresh))

    internal fun clearGoogleDriveTokens() = changeConnection { checkNotNull(driveCredentialStore).clear() }

    // In-memory comparison only: never log, serialize or persist these values.
    internal fun connectionIdentity(service: Int): List<String> =
        when (SyncManager.SyncService.fromInt(service)) {
            SyncManager.SyncService.SYNCYOMI -> listOf(clientHost().get(), clientAPIKey().get())
            SyncManager.SyncService.WEB_DAV -> listOf(
                webDavUrl().get(),
                webDavFolder().get(),
                webDavUsername().get(),
                webDavPassword().get(),
            )
            // KMK --> A token may rotate inside an exchange. Reauthorization also invalidates a same-token login.
            SyncManager.SyncService.GOOGLE_DRIVE -> GoogleDriveService.withConnectionLock {
                listOf(GoogleDriveService.currentConnectionEpoch().toString(), requestRevision())
            }
            // KMK <--
            SyncManager.SyncService.NONE -> emptyList()
        }

    // KMK -->
    // Selection survives a build without OAuth. Check presence only, never decrypt on the UI thread.
    private fun drivePair() = preferenceStore.getString(DriveCredentialStore.PAIR, "")
    private fun legacyRefresh() = preferenceStore.getString(DriveCredentialStore.REFRESH, "")

    internal fun hasDriveCredentials() = drivePair().get().isNotEmpty() || legacyRefresh().get().isNotBlank()

    internal fun driveCredentialChanges() = combine(
        drivePair().changes().map { it.isNotEmpty() },
        legacyRefresh().changes().map { it.isNotBlank() },
    ) { pair, legacy -> pair || legacy }.distinctUntilChanged()

    fun isSyncEnabled(): Boolean = when (SyncManager.SyncService.fromInt(syncService().get())) {
        SyncManager.SyncService.NONE -> false
        SyncManager.SyncService.GOOGLE_DRIVE -> driveConfigured && hasDriveCredentials()
        SyncManager.SyncService.SYNCYOMI, SyncManager.SyncService.WEB_DAV -> true
    }

    internal fun syncEnabledChanges() = syncService().changes().distinctUntilChanged().flatMapLatest { service ->
        if (service == SyncManager.SyncService.GOOGLE_DRIVE.value && driveConfigured) {
            driveCredentialChanges()
        } else {
            flowOf(isSyncEnabled())
        }
    }.distinctUntilChanged()
    // KMK <--

    fun getSyncSettings(): SyncSettings {
        return SyncSettings(
            libraryEntries = preferenceStore.getBoolean("sync_library_entries", true).get(),
            categories = preferenceStore.getBoolean("sync_categories", true).get(),
            chapters = preferenceStore.getBoolean("sync_chapters", true).get(),
            tracking = preferenceStore.getBoolean("sync_tracking", true).get(),
            history = preferenceStore.getBoolean("sync_history", true).get(),
            appSettings = preferenceStore.getBoolean("sync_appSettings", true).get(),
            extensionStores = preferenceStore.getBoolean("sync_extensionStores", true).get(),
            sourceSettings = preferenceStore.getBoolean("sync_sourceSettings", true).get(),
            privateSettings = preferenceStore.getBoolean("sync_privateSettings", false).get(),

            // SY -->
            customInfo = preferenceStore.getBoolean("sync_customInfo", true).get(),
            // KMK -->
            // Previously ignored by the sync SQL. Require a saved choice before exporting extra owners.
            readEntries = preferenceStore.getBoolean("sync_readEntries", false).get(),
            // KMK <--
            savedSearchesFeeds = preferenceStore.getBoolean("sync_savedSearchesFeeds", true).get(),
            // SY <--
        )
    }

    fun setSyncSettings(syncSettings: SyncSettings) {
        preferenceStore.getBoolean("sync_library_entries", true).set(syncSettings.libraryEntries)
        preferenceStore.getBoolean("sync_categories", true).set(syncSettings.categories)
        preferenceStore.getBoolean("sync_chapters", true).set(syncSettings.chapters)
        preferenceStore.getBoolean("sync_tracking", true).set(syncSettings.tracking)
        preferenceStore.getBoolean("sync_history", true).set(syncSettings.history)
        preferenceStore.getBoolean("sync_appSettings", true).set(syncSettings.appSettings)
        preferenceStore.getBoolean("sync_extensionStores", true).set(syncSettings.extensionStores)
        preferenceStore.getBoolean("sync_sourceSettings", true).set(syncSettings.sourceSettings)
        preferenceStore.getBoolean("sync_privateSettings", false).set(syncSettings.privateSettings)

        // SY -->
        preferenceStore.getBoolean("sync_customInfo", true).set(syncSettings.customInfo)
        // KMK -->
        preferenceStore.getBoolean("sync_readEntries", false).set(syncSettings.readEntries)
        // KMK <--
        preferenceStore.getBoolean("sync_savedSearchesFeeds", true).set(syncSettings.savedSearchesFeeds)
        // SY <--
    }

    fun getSyncTriggerOptions(): SyncTriggerOptions {
        return SyncTriggerOptions(
            syncOnChapterRead = preferenceStore.getBoolean("sync_on_chapter_read", false).get(),
            syncOnChapterOpen = preferenceStore.getBoolean("sync_on_chapter_open", false).get(),
            syncOnAppStart = preferenceStore.getBoolean("sync_on_app_start", false).get(),
            syncOnAppResume = preferenceStore.getBoolean("sync_on_app_resume", false).get(),
        )
    }

    fun setSyncTriggerOptions(syncTriggerOptions: SyncTriggerOptions) {
        preferenceStore.getBoolean("sync_on_chapter_read", false)
            .set(syncTriggerOptions.syncOnChapterRead)
        preferenceStore.getBoolean("sync_on_chapter_open", false)
            .set(syncTriggerOptions.syncOnChapterOpen)
        preferenceStore.getBoolean("sync_on_app_start", false)
            .set(syncTriggerOptions.syncOnAppStart)
        preferenceStore.getBoolean("sync_on_app_resume", false)
            .set(syncTriggerOptions.syncOnAppResume)
    }

    // KMK -->
    fun showSyncingProgressBanner() = preferenceStore.getBoolean(
        Preference.appStateKey("pref_show_syncing_progress_banner_key"),
        true,
    )
    // KMK <--
}
