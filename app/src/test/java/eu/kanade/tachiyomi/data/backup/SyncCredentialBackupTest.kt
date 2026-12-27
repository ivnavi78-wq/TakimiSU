package eu.kanade.tachiyomi.data.backup

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncSecretStore
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.PreferenceStore

class SyncCredentialBackupTest {
    @Test
    fun `only private manual backup requests portable credentials and never ciphertext`() {
        val api = SyncSecretStore.API_KEY
        val dav = SyncSecretStore.DAV_PASSWORD
        val store = mockk<PreferenceStore> {
            every { getAll() } returns mapOf(
                "reader_orientation" to 1,
                api to "legacy-fixture",
                SyncSecretStore.protectedKey(api) to "fixture-ciphertext",
                SyncSecretStore.protectedKey(dav) to "fixture-ciphertext",
            )
        }
        val preferences = mockk<SyncPreferences> {
            every { exportConnectionSecrets() } returns mapOf(api to "fixture-api", dav to "fixture-dav")
        }
        val creator = PreferenceBackupCreator(mockk(), store) { preferences }
        assertEquals(listOf("reader_orientation"), creator.createApp(false).map { it.key })
        assertEquals(listOf("reader_orientation"), creator.createApp(true, forSync = true).map { it.key })
        verify(exactly = 0) { preferences.exportConnectionSecrets() }
        val backup = creator.createApp(true).associate { it.key to it.value }
        assertEquals(StringPreferenceValue("fixture-api"), backup[api])
        assertEquals(StringPreferenceValue("fixture-dav"), backup[dav])
        assertFalse(backup.keys.any { it.startsWith("__APP_STATE_") })
        verify(exactly = 1) { preferences.exportConnectionSecrets() }
    }

    @Test
    fun `legacy manual restore routes strings through credential storage and rejects wrong type`() = runBlocking {
        val store = mockk<PreferenceStore> {
            every { getAll() } returns emptyMap<String, Any>()
        }
        val preferences = mockk<SyncPreferences>(relaxUnitFun = true)
        val restorer = PreferenceRestorer(mockk(), mockk(), store) { preferences }
        val settings = listOf(
            BackupPreference(SyncSecretStore.API_KEY, StringPreferenceValue("fixture-api")),
            BackupPreference(SyncSecretStore.DAV_PASSWORD, StringPreferenceValue("fixture-dav")),
            BackupPreference("sync_service", IntPreferenceValue(1)),
        )
        val wrongType = BackupPreference(SyncSecretStore.API_KEY, IntPreferenceValue(7))
        assertEquals(3, restorer.restoreApp(settings.drop(1) + wrongType, null))
        assertEquals(4, restorer.restoreApp(settings + settings.first(), null))
        verify(exactly = 0) { preferences.restoreConnection(any(), any()) }
        assertEquals(0, restorer.restoreApp(settings, null))
        verify(exactly = 1) {
            preferences.restoreConnection(mapOf(SyncSecretStore.API_KEY to "fixture-api", SyncSecretStore.DAV_PASSWORD to "fixture-dav"), 1)
        }
        verify(exactly = 0) { store.getString(any(), any()) }
    }

    @Test
    fun `source backups reject noncanonical preference files before opening anything`() = runBlocking {
        val restorer = PreferenceRestorer(mockk(), mockk(), mockk())
        val keys = listOf("app.takimisu.dev_preferences", "2", "source_", "source_+2", "source_03", "source_1/other")
        assertEquals(keys.size, restorer.restoreSource(keys.map { BackupSourcePreferences(it, emptyList()) }))
    }
}
