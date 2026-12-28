package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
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
        for (key in listOf(
            Preference.appStateKey("connection_google_drive_token_pair_v1"),
            Preference.appStateKey("protected_sync_secret_v1_connection_sync_client_api_key"),
            Preference.appStateKey("protected_sync_secret_v1_connection_webdav_password"),
        )) {
            assertFalse(BackupPreferencePolicy.allowApp(key, true))
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true))
        }
        assertFalse(BackupPreferencePolicy.allowSource(Preference.appStateKey("fixture"), true))
        // KMK --> Include keys left behind by legacy versions before startup cleanup.
        for (key in listOf(
            "takimisu_last_library_update_summary_v1",
            "takimisu_update_diagnostics_consent_v1",
            "takimisu_update_history_v1",
            "takimisu_timing_v1_statistics",
            "takimisu_timing_history_v1_statistics",
            "takimisu_manual_diagnostics_v1",
        )) {
            // KMK <--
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

    @Test
    fun `raw local identity and cache keys never transfer in native or sync backup`() {
        for (key in listOf(
            "takimisu_manga_notes_json_v1",
            "takimisu_pinned_manga_ids_v1",
            "takimisu_manga_ratings_json_v1",
            "takimisu_radar_custom_queries_json_v1",
            "takimisu_scan_gpu_presets_v1",
            "takimisu_manga_autoscroll_speeds_v1",
            "takimisu_source_radar_ignored_manga_v1",
            "takimisu_radar_batch_category_ids_v1",
            "takimisu_audit_frozen_category_id_v1",
        )) {
            assertTrue(BackupPreferencePolicy.isLocalIdentityKey(key))
            assertFalse(BackupPreferencePolicy.allowApp(key, false))
            assertFalse(BackupPreferencePolicy.allowApp(key, true))
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true))
        }
        for (key in listOf(
            "takimisu_source_radar_cache_v4",
            "takimisu_radar_donor_memory_v1",
            "takimisu_download_cleanup_last_run_v1",
        )) {
            assertFalse(BackupPreferencePolicy.allowApp(key, true))
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true))
        }
        assertTrue(BackupPreferencePolicy.allowApp("takimisu_reader_autoscroll_speed_v1", false, forSync = true))
    }

    // KMK -->
    @Test
    fun legacyConnectionsAndAccountListsRequirePrivateManualBackup() {
        for (key in listOf(
            "discord_accounts", "pref_connections_password_1", "pref_connections_username_1",
            "connection_token_1", Preference.privateKey("connection_token_1"),
            "webdav_url", "webdav_username", "webdav_password", "webdav_folder",
            "connection_webdav_folder", "sync_client_host", "sync_client_api_key",
        )) {
            assertFalse(BackupPreferencePolicy.allowApp(key, false), key)
            assertTrue(BackupPreferencePolicy.allowApp(key, true), key)
            assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true), key)
        }
        for (key in listOf("pref_mangasync_username_2", "pref_mangasync_password_2", "track_token_2")) {
            assertFalse(BackupPreferencePolicy.allowApp(key, false), key)
            assertTrue(BackupPreferencePolicy.allowApp(key, true), key)
        }
        for (key in listOf("google_drive_access_token", "google_drive_refresh_token", "track_pkce_code_verifier_2")) {
            assertFalse(BackupPreferencePolicy.allowApp(key, true), key)
        }
    }

    @Test
    fun unmarkedSourceCredentialsRequireExplicitConsent() {
        for (key in listOf(
            "extension.api_key", "pref-accessToken", "provider_session_id", "reader_password_2",
            "server.refresh_token.42", "pref_kavita_APIURL", "site.cookie", "auth_token2",
            "APIKEY", "APIURL", "api_key", "api-token", "username", "password", "Authorization",
            "token", "accessToken", "refresh_token", "client secret", "cookie", "cookies", "session_id",
            "auth", "auth_token", "bearer_token", "login", "email", "passwd", "api_key_header", "session", "secret",
        )) {
            assertFalse(BackupPreferencePolicy.allowSource(key, false), key)
            assertTrue(BackupPreferencePolicy.allowSource(key, true), key)
        }
        for (key in listOf("preferred_language", "show_username", "token_color", "cookie_notice_seen")) {
            assertTrue(BackupPreferencePolicy.allowSource(key, false), key)
        }
    }

    @Test
    fun extensionAccountBundlesAndServerLocationsRequirePrivateExport() {
        // ReManga, LibGroup, Komga and LANraragi preference names.
        for (key in listOf(
            "email", "password", "TokenStore", "user_id", "expires_in", "bearer_token",
            "Address", "API key", "Username", "Password", "hostname", "apiKey", "site.token_store.2",
        )) {
            assertFalse(BackupPreferencePolicy.allowSource(key, false), key)
            assertTrue(BackupPreferencePolicy.allowSource(key, true), key)
        }
        for (key in listOf("DOMAIN_PREF_EX", "ScanlatorUsername", "Source display name", "Default libraries", "customLabel")) {
            assertTrue(BackupPreferencePolicy.allowSource(key, false), key)
        }
    }

    @Test
    fun legacyPrivatePrefixesCannotReenableDeviceOnlySecrets() {
        for (key in listOf("google_drive_refresh_token", "connection_google_drive_access_token", "track_pkce_code_verifier_1")) {
            val marked = Preference.privateKey(key)
            assertFalse(BackupPreferencePolicy.allowApp(marked, true), key)
            assertFalse(BackupPreferencePolicy.allowApp(Preference.privateKey(marked), true), key)
            assertFalse(BackupPreferencePolicy.allowApp(marked, true, forSync = true), key)
        }
        for (key in listOf("connection_webdav_password", "sync_client_api_key", "discord_accounts")) {
            val marked = Preference.privateKey(key)
            assertTrue(BackupPreferencePolicy.allowApp(marked, true), key)
            assertFalse(BackupPreferencePolicy.allowApp(marked, true, forSync = true), key)
        }
    }

    @Test
    fun encryptionStateAndOldSyncConsentCannotLeakThroughLegacyNames() {
        for (name in listOf("sql_password", "cbz_password", "encrypt_database", Preference.appStateKey("fixture"))) {
            for (key in listOf(name, Preference.privateKey(name))) {
                for (consent in listOf(false, true)) {
                    assertFalse(BackupPreferencePolicy.allowApp(key, consent), key)
                    assertFalse(BackupPreferencePolicy.allowApp(key, consent, forSync = true), key)
                }
            }
        }
        for (name in listOf("privateSettings", "sync_privateSettings")) {
            for (key in listOf(name, Preference.privateKey(name))) {
                assertFalse(BackupPreferencePolicy.allowApp(key, true, forSync = true), key)
                assertFalse(BackupPreferencePolicy.allowApp(key, true), key)
                assertFalse(BackupPreferencePolicy.allowApp(key, false), key)
            }
        }
        for (key in listOf("eh_ipb_member_id", "eh_ipb_pass_hash", "eh_igneous", "eh_sessionCookie", "eh_settingsKey", "eh_hathPerksCookie")) {
            for (sync in listOf(false, true)) {
                assertFalse(BackupPreferencePolicy.allowApp(key, false, sync), key)
                assertTrue(BackupPreferencePolicy.allowApp(key, true, sync), key)
            }
        }
    }

    @Test
    fun serverAddressesDeviceIdsAndAccountVariantsRespectConsent() {
        for (key in listOf(
            "exmanga_email", "exmanga_name", "exmanga_password", "exmanga_token",
            "device_id", "pref_custom_base_url_91234567", "USER_ID_2", "EMAIL.3", "TokenStore_1",
            "server.username.4", "remanga_user_id", "account-email", "auth.deviceId", "pref_expires_in_5",
        )) {
            assertFalse(BackupPreferencePolicy.allowSource(key, false), key)
            assertTrue(BackupPreferencePolicy.allowSource(key, true), key)
        }
        for (key in listOf(
            "ScanlatorUsername", "show_username", "show_user_id", "device_id_visible", "token_color",
            "imageResolution_ru", "address_label", "pref_custom_base_url_enabled", "customLabel", "DOMAIN_PREF_EX",
        )) {
            assertTrue(BackupPreferencePolicy.allowSource(key, false), key)
        }
        assertFalse(BackupPreferencePolicy.allowSource(Preference.privateKey(Preference.appStateKey("fixture")), true))
    }

    @Test
    fun retiredConsentAndUnprefixedOauthNeverTravel() {
        for (key in listOf("auto_upload_logs", Preference.privateKey("auto_upload_logs"))) {
            assertFalse(BackupPreferencePolicy.allowSource(key, false))
            assertFalse(BackupPreferencePolicy.allowSource(key, true))
        }
        for (key in listOf("analytics", "crashlytics", "connection_google_drive_access_token", "connection_google_drive_refresh_token")) {
            for (includePrivate in listOf(false, true)) {
                assertFalse(BackupPreferencePolicy.allowApp(key, includePrivate))
                assertFalse(BackupPreferencePolicy.allowApp(key, includePrivate, forSync = true))
            }
        }
    }

    @Test
    fun consentStaysLocalForBothNamespaces() {
        for (name in listOf("privateSettings", "sync_privateSettings", "auto_upload_logs", "takimisu_update_diagnostics_consent_v1", "analytics", "crashlytics")) {
            for (key in listOf(name, Preference.privateKey(name), Preference.privateKey(Preference.privateKey(name)))) {
                for (includePrivate in listOf(false, true)) {
                    assertFalse(BackupPreferencePolicy.allowApp(key, includePrivate), key)
                    assertFalse(BackupPreferencePolicy.allowApp(key, includePrivate, forSync = true), key)
                    assertFalse(BackupPreferencePolicy.allowSource(key, includePrivate), key)
                }
            }
        }
    }

    @Test
    fun structuredExtensionSettingsAreTransferredOnlyAsAWhole() {
        for (value in listOf(
            """{"profiles":[{"description":"abc"},{"credentials":{"accessToken":"legacy"}}]}""",
            """{"data":"{\"password\":\"legacy\"}"}""",
            """{"server":{"auth":{"access_token":"legacy"}}}""",
            """{"host":"https://account:password@example.invalid/"}""",
            "https://example.invalid/share?sort=rating&access%5Ftoken=legacy",
            "https://example.invalid/#token=legacy",
            "HTTP://legacy:password@localhost",
            "Authorization: Basic legacy",
            "Bearer legacy",
            "X-User: test\r\nCookie: session=legacy",
            "X-API-KEY: legacy",
            """{"broken":{"password":"legacy" """,
        )) {
            val row = BackupPreference("unknown_provider_bundle", StringPreferenceValue(value))
            val group = BackupPreference("filters", StringSetPreferenceValue(setOf("test", value)))
            for (setting in listOf(row, group)) {
                assertFalse(BackupPreferencePolicy.allowSource(setting, includePrivate = false))
                assertTrue(BackupPreferencePolicy.allowSource(setting, includePrivate = true))
            }
        }
    }

    @Test
    fun publicExtensionDisplaySettingsStillRoundTrip() {
        for (value in listOf(
            """{"sort":"date","flags":["id","password"],"token_color":"blue","show_username":true}""",
            """[{"label":"server","path":"https://example.invalid/?lang=ru"}]""",
            "https://example.invalid/list?filters=token&cookie_notice_seen=1",
            "Article: How to refresh a token",
            "Cookie monster",
            "Bearer",
        )) {
            val row = BackupPreference("public", StringPreferenceValue(value))
            assertTrue(BackupPreferencePolicy.allowSource(row, includePrivate = false))
        }
        assertTrue(BackupPreferencePolicy.allowSource(BackupPreference("layout", IntPreferenceValue(3)), false))
        for (name in listOf("site.apiKeyHeader", "account.address_1", "server.hostname", "profile.idToken", "sessionCookie", "X-API-Key")) {
            assertFalse(BackupPreferencePolicy.allowSource(name, includePrivate = false), name)
            assertTrue(BackupPreferencePolicy.allowSource(name, includePrivate = true), name)
        }
    }
    // KMK <--
}
