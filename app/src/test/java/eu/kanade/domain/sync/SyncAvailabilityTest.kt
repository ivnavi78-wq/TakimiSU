package eu.kanade.domain.sync

import eu.kanade.tachiyomi.data.sync.SyncManager.SyncService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

// KMK -->
class SyncAvailabilityTest {
    @Test
    fun workerAndLibraryAgreeOnDriveReadiness() = runBlocking {
        for (configured in listOf(false, true)) {
            for (credentials in listOf(null, DriveCredentialStore.PAIR, DriveCredentialStore.REFRESH)) {
                val store = InMemoryPreferenceStore(
                    sequence {
                        yield(InMemoryPreference("sync_service", SyncService.GOOGLE_DRIVE.value, 0))
                        if (credentials != null) yield(InMemoryPreference(credentials, "fixture", ""))
                    },
                )
                val preferences = SyncPreferences(store, driveConfigured = configured)
                val ready = configured && credentials != null
                assertEquals(ready, preferences.isSyncEnabled())
                assertEquals(ready, preferences.syncEnabledChanges().first())
                assertEquals(SyncService.GOOGLE_DRIVE.value, preferences.syncService().get())
            }
        }
    }

    @Test
    fun otherServicesDoNotRequireGoogleConfiguration() = runBlocking {
        for (service in listOf(SyncService.NONE, SyncService.WEB_DAV, SyncService.SYNCYOMI)) {
            val store = InMemoryPreferenceStore(sequenceOf(InMemoryPreference("sync_service", service.value, 0)))
            val preferences = SyncPreferences(store, driveConfigured = false)
            assertEquals(service != SyncService.NONE, preferences.isSyncEnabled())
            assertEquals(preferences.isSyncEnabled(), preferences.syncEnabledChanges().first())
        }
    }
}
// KMK <--
