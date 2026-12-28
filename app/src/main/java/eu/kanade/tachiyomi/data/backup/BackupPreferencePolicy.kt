package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tachiyomi.core.common.preference.Preference
import java.net.URI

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
    // Migrations 59 and 66. Old exports can still contain the original names or their intermediate private spelling.
    private val legacyEncryptionState = setOf("sql_password", "cbz_password", "encrypt_database")
    private val legacyPrivateSettings = setOf(
        "password_protect_downloads", "enable_exhentai", "eh_ipb_member_id", "eh_ipb_pass_hash", "eh_igneous",
        "eh_ehSettingsProfile", "eh_exhSettingsProfile", "eh_settingsKey", "eh_sessionCookie", "eh_hathPerksCookie",
    )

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

    // KMK --> A backup is never consent to automatic log uploads or private transfers on another device.
    private val deviceOnlyKeys = setOf(
        "privateSettings",
        "sync_privateSettings",
        "auto_upload_logs",
        "verbose_logging",
        "eh_log_level",
        "takimisu_update_diagnostics_consent_v1",
        "analytics",
        "crashlytics",
    )

    private val privatePrefix = Preference.privateKey("")

    private fun unwrappedKey(key: String): String {
        var start = 0
        while (key.startsWith(privatePrefix, start)) start += privatePrefix.length
        return key.substring(start)
    }

    private fun isDeviceOnly(raw: String): Boolean = Preference.isAppState(raw) || raw in deviceOnlyKeys || raw.startsWith("eh_debug_toggle_")
    // KMK <--

    fun allowApp(key: String, includePrivate: Boolean, forSync: Boolean = false): Boolean {
        // KMK -->
        // Retired telemetry toggles and OAuth grants must never be revived by old backups.
        val rawKey = unwrappedKey(key)
        if (isDeviceOnly(rawKey) || rawKey in legacyEncryptionState) return false
        if (rawKey.startsWith("connection_google_drive_")) return false
        if (rawKey.startsWith("google_drive_") || rawKey.startsWith("track_pkce_code_verifier_")) return false
        // A custom compression proxy receives the original page URLs. Keep its selection and endpoint together.
        if (rawKey == "data_saver_server" || rawKey == "data_saver") return includePrivate && !forSync
        if (isConnectionCredential(rawKey) || rawKey in legacyPrivateAppKeys) return includePrivate && !forSync
        if (forSync && isSyncConfiguration(rawKey)) return false
        if (rawKey in legacyPrivateSettings || rawKey.startsWith("pref_mangasync_") || rawKey.startsWith("track_token_")) return includePrivate
        // KMK <--
        if (rawKey == "sync_etag" || rawKey == "takimisu_portable_tachibk_v2" ||
            isLocalIdentityKey(rawKey) || rawKey in localCacheKeys
        ) {
            return false
        }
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
        // Jellyfin stores a persistent device ID. Mango migrates Address to pref_custom_base_url_<source ID>.
        "deviceid", "prefcustombaseurl", "exmanganame",
        "bearer", "oauth", "basicauth", "proxyauthorization", "setcookie", "sessioncookie", "clientid", "xapikey", "idtoken", "csrftoken",
    )

    // Older extensions may prefix secrets with a namespace or suffix them with an account number.
    // Match credential fields at a key boundary, not display options like show_username or token_color.
    private val sourceCredentialSuffix = Regex(
        "(?:^|[^a-z0-9])(?:api[_. -]?(?:key|url|token)|(?:access|refresh|auth|bearer|id|csrf)[_. -]?token|" +
            "client[_. -]?secret|session[_. -]?(?:id|cookie)|token[_. -]?store|api[_. -]?key[_. -]?header|password|passwd|authorization|token|cookies?)(?:[_. -]?[0-9]+)?$",
        RegexOption.IGNORE_CASE,
    )

    // Restrict account fields to credential namespaces so public filters such as show_username survive.
    // The mihon-remanga fork stores ExManga account details under exmanga_email/password/token.
    private val sourceAccountField = Regex(
        "(?:^|[^a-z0-9])(?:account|auth|login|pref|server|remanga|exmanga)[_. -]+(?:user[_. -]?(?:name|id)|email|expires[_. -]?in|device[_. -]?id|hostname|address|custom[_. -]?base[_. -]?url|secret|session)(?:[_. -]?[0-9]+)?$",
        RegexOption.IGNORE_CASE,
    )

    fun allowSource(key: String, includePrivate: Boolean): Boolean {
        if (isDeviceOnly(unwrappedKey(key))) return false
        if (includePrivate) return true
        val normalized = key.filter { it.isLetterOrDigit() }.lowercase().trimEnd { it in '0'..'9' }
        return !Preference.isPrivate(key) && normalized !in privateSourceKeys &&
            !sourceCredentialSuffix.containsMatchIn(key) && !sourceAccountField.containsMatchIn(key)
    }

    /** Some configurable sources store an entire account or a request header under a display preference key. */
    fun allowSource(pref: BackupPreference, includePrivate: Boolean): Boolean {
        if (!allowSource(pref.key, includePrivate)) return false
        if (includePrivate) return true
        return when (val data = pref.value) {
            is StringPreferenceValue -> !hasCredentials(data.value)
            is StringSetPreferenceValue -> data.value.none { hasCredentials(it) }
            else -> true
        }
    }

    private val authorizationHeader = Regex(
        """(?:^|[\r\n])[ \t]*(?:(?:proxy-)?authorization|cookie|set-cookie|x-api-key)[ \t]*:|^(?:Bearer|Basic)[ \t]+\S""",
        RegexOption.IGNORE_CASE,
    )

    private fun hasCredentials(value: String, depth: Int = 0): Boolean {
        val raw = value.trim()
        if (raw.isEmpty()) return false
        if (authorizationHeader.containsMatchIn(raw)) return true
        if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) {
            val uri = try {
                URI(raw)
            } catch (_: java.net.URISyntaxException) {
                // Malformed addresses can still carry a password or query credentials.
                return '@' in raw || '?' in raw || '#' in raw
            }
            return uri.rawUserInfo != null || '@' in uri.rawAuthority.orEmpty() ||
                carriesPrivateParameter(uri.query) || carriesPrivateParameter(uri.fragment)
        }
        if (raw.first() != '{' && raw.first() != '[') return false
        if ('"' !in raw) return false
        // Bound work for opaque extension data. Never emit a partial object or a partial set.
        if (raw.length > 65_536 || depth >= 2) return true
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (_: IllegalArgumentException) {
            return true
        }
        return hasPrivateField(root, depth)
    }

    private fun carriesPrivateParameter(query: String?) =
        query != null && query.splitToSequence('&', ';', '?').any {
            '=' in it && !allowSource(it.substringBefore('='), includePrivate = false)
        }

    private fun hasPrivateField(root: JsonElement, depth: Int): Boolean {
        val remaining = ArrayDeque<JsonElement>()
        remaining.add(root)
        while (remaining.isNotEmpty()) {
            when (val item = remaining.removeLast()) {
                is JsonObject -> {
                    if (item.keys.any { !allowSource(it, includePrivate = false) }) return true
                    remaining.addAll(item.values)
                }
                is JsonArray -> remaining.addAll(item)
                is JsonPrimitive -> if (item.isString && hasCredentials(item.content, depth + 1)) return true
            }
        }
        return false
    }
    // KMK <--
}
