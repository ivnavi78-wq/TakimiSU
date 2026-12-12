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
    )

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
        if (key == "analytics" || key == "crashlytics" || key.startsWith("connection_google_drive_")) return false
        // KMK <--
        if (Preference.isAppState(key) || key == "sync_etag" || key == "takimisu_portable_tachibk_v2" ||
            isLocalIdentityKey(key) || key in localCacheKeys
        ) {
            return false
        }
        if (forSync && isSyncConfiguration(key)) return false
        return includePrivate || (!Preference.isPrivate(key) && key !in legacyPrivateAppKeys)
    }

    fun allowSource(key: String, includePrivate: Boolean): Boolean =
        !Preference.isAppState(key) && (includePrivate || !Preference.isPrivate(key))
}
