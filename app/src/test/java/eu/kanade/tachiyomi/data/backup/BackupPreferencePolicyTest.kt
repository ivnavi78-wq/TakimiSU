package eu.kanade.tachiyomi.data.backup

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

class BackupPreferencePolicyTest {
    @Test
    fun `legacy credentials require explicit private manual backup`() {
        for (key in listOf("connection_sync_client_api_key", "connection_webdav_password", "connection_webdav_username")) {
            assertFalse(BackupPreferencePolicy.allowApp(key, false))
            assertTrue(BackupPreferencePolicy.allowApp(key, true))
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true))
        }
    }

    @Test
    fun `sync cannot transfer its own configuration or consent`() {
        for (key in listOf("sync_service", "sync_privateSettings", "sync_on_app_start", "connection_webdav_folder", "connection_google_drive_refresh_token")) {
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true))
        }
    }

    @Test
    fun `internal state never transfers even in private exports`() {
        assertFalse(BackupPreferencePolicy.allowApp("sync_etag", true))
        assertFalse(BackupPreferencePolicy.allowApp(Preference.appStateKey("unique_device_id"), true))
        assertFalse(BackupPreferencePolicy.allowSource(Preference.appStateKey("fixture"), true))
        for (key in listOf("takimisu_last_library_update_summary_v1", "takimisu_update_diagnostics_consent_v1")) {
            val localKey = Preference.appStateKey(key)
            assertFalse(BackupPreferencePolicy.allowApp(localKey, true))
            assertFalse(BackupPreferencePolicy.allowApp(localKey, true, forSync = true))
            assertFalse(BackupPreferencePolicy.allowSource(localKey, true))
        }
    }

    @Test
    fun `ordinary settings and explicit private settings retain intended behavior`() {
        assertTrue(BackupPreferencePolicy.allowApp("reader_orientation", false, forSync = true))
        val privateKey = Preference.privateKey("fixture")
        assertFalse(BackupPreferencePolicy.allowApp(privateKey, false))
        assertTrue(BackupPreferencePolicy.allowApp(privateKey, true))
        assertFalse(BackupPreferencePolicy.allowSource(privateKey, false))
        assertTrue(BackupPreferencePolicy.allowSource(privateKey, true))
    }
}
