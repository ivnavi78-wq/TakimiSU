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

    private fun isSyncConfiguration(key: String): Boolean =
        key.startsWith("sync_") ||
            key.startsWith("connection_sync_") ||
            key.startsWith("connection_webdav_") ||
            key.startsWith("connection_google_drive_")

    fun allowApp(key: String, includePrivate: Boolean, forSync: Boolean = false): Boolean {
        if (Preference.isAppState(key) || key == "sync_etag" || key == "takimisu_portable_tachibk_v2") return false
        if (forSync && isSyncConfiguration(key)) return false
        return includePrivate || (!Preference.isPrivate(key) && key !in legacyPrivateAppKeys)
    }

    fun allowSource(key: String, includePrivate: Boolean): Boolean =
        !Preference.isAppState(key) && (includePrivate || !Preference.isPrivate(key))
}
