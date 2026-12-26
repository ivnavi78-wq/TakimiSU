package eu.kanade.tachiyomi.data.backup

import tachiyomi.core.common.preference.Preference

/** Preserve legacy on-device preference keys; enforce privacy at the transfer boundary. */
internal object BackupPreferencePolicy {
    private val legacyPrivateAppKeys = setOf(
        "connection_sync_client_api_key",
        "connection_webdav_username",
        "connection_webdav_password",
        "connection_webdav_url",
        "connection_sync_client_host",
        // KMK --> Before SyncPrefKeyMigration, these could be restored as ordinary preferences.
        "connection_webdav_folder",
        "sync_client_host",
        "sync_client_api_key",
        "webdav_url",
        "webdav_username",
        "webdav_password",
        "webdav_folder",
        // KMK <--
    )

    // KMK -->
    // Each serialized Discord account also contains its token. Require an explicit private manual export.
    private fun isConnectionCredential(key: String): Boolean =
        key == "discord_accounts" || key.startsWith("pref_connections_") ||
            key.startsWith("connection_token_")
    // KMK <--

    // These keys contain database-local manga/category IDs. The native portable payload
    // already carries their transferable forms. Never apply the raw copies on another database.
    private val localIdentityKeys = setOf(
        "takimisu_manga_notes_json_v1",
        "takimisu_pinned_manga_ids_v1",
        "takimisu_manga_ratings_json_v1",
        "takimisu_radar_custom_queries_json_v1",
        "takimisu_scan_gpu_presets_v1",
        "takimisu_manga_autoscroll_speeds_v1",
        "takimisu_source_radar_ignored_manga_v1",
        "takimisu_radar_batch_category_ids_v1",
        "takimisu_audit_frozen_category_id_v1",
    )

    private val localCacheKeys = setOf(
        "takimisu_source_radar_cache_v4",
        "takimisu_radar_donor_memory_v1",
        "takimisu_download_cleanup_last_run_v1",
    )

    fun isLocalIdentityKey(key: String): Boolean = key in localIdentityKeys

    private fun isSyncConfiguration(key: String): Boolean =
        key.startsWith("sync_") ||
            key.startsWith("connection_sync_") ||
            key.startsWith("connection_webdav_")

    fun allowApp(key: String, includePrivate: Boolean, forSync: Boolean = false): Boolean {
        // KMK -->
        // Retired telemetry toggles and OAuth grants must never be revived by old backups.
        val rawKey = key.removePrefix(Preference.privateKey(""))
        if (rawKey == "analytics" || rawKey == "crashlytics" || rawKey.startsWith("connection_google_drive_")) return false
        if (rawKey.startsWith("google_drive_") || rawKey.startsWith("track_pkce_code_verifier_")) return false
        if (isConnectionCredential(rawKey) || rawKey in legacyPrivateAppKeys) return includePrivate && !forSync
        if (key.startsWith("pref_mangasync_") || key.startsWith("track_token_")) return includePrivate
        // KMK <--
        if (Preference.isAppState(key) || key == "sync_etag" || key == "takimisu_portable_tachibk_v2" ||
            isLocalIdentityKey(key) || key in localCacheKeys
        ) {
            return false
        }
        if (forSync && isSyncConfiguration(key)) return false
        // KMK -->
        return includePrivate || !Preference.isPrivate(key)
        // KMK <--
    }

    // KMK -->
    // Kavita.loadOAuth reads APIKEY and APIURL from extension preferences without the private prefix.
    // Treat common legacy credential keys the same as explicitly marked source secrets.
    private val privateSourceKeys = setOf(
        "apikey", "apiurl", "apitoken", "username", "password", "authorization",
        "token", "accesstoken", "refreshtoken", "clientsecret", "cookie", "cookies", "sessionid",
        "auth", "authtoken", "bearertoken", "login", "email", "passwd", "apikeyheader", "session", "secret",
        // LibGroup (MangaLib) serializes the whole authorization response under TokenStore.
        "tokenstore", "userid", "expiresin",
        // Private server locations in Komga and LANraragi can contain credentials.
        "address", "hostname",
    )

    // Older extensions may prefix secrets with a namespace or suffix them with an account number.
    // Match credential fields at a key boundary, not display options like show_username or token_color.
    private val sourceCredentialSuffix = Regex(
        "(?:^|[^a-z0-9])(?:api[_. -]?(?:key|url|token)|(?:access|refresh|auth|bearer)[_. -]?token|" +
            "client[_. -]?secret|session[_. -]?id|token[_. -]?store|password|passwd|authorization|token|cookies?)(?:[_. -]?[0-9]+)?$",
        RegexOption.IGNORE_CASE,
    )

    fun allowSource(key: String, includePrivate: Boolean): Boolean {
        if (Preference.isAppState(key)) return false
        if (includePrivate) return true
        val normalized = key.filter { it.isLetterOrDigit() }.lowercase()
        return !Preference.isPrivate(key) && normalized !in privateSourceKeys && !sourceCredentialSuffix.containsMatchIn(key)
    }
    // KMK <--
}
