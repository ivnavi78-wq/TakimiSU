package eu.kanade.domain.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/** Device-local encryption for portable self-hosted sync secrets. */
// KMK -->
class SyncSecretStore internal constructor(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(PreferenceManager.getDefaultSharedPreferences(context.applicationContext))
    // KMK <--

    companion object {
        internal const val API_KEY = "connection_sync_client_api_key"
        internal const val DAV_PASSWORD = "connection_webdav_password"
        internal val portableKeys = setOf(API_KEY, DAV_PASSWORD)
        internal fun protectedKey(key: String): String {
            require(key in portableKeys)
            return Preference.appStateKey("protected_sync_secret_v1_$key")
        }
        private fun alias(key: String) = "takimisu_sync_secret_v1_$key"
    }

    @Synchronized
    internal fun read(key: String): String = try {
        val protected = protectedKey(key)
        if (preferences.contains(protected)) {
            val value = checkNotNull(preferences.getString(protected, null))
            SyncCredentialCipher.open(
                SyncAndroidKeyStore.key(alias(key), allowCreate = false),
                value,
                key,
            ).toString(Charsets.UTF_8)
        } else {
            preferences.getString(key, "").orEmpty()
        }
    } catch (_: Exception) {
        throw IllegalStateException("Unable to read sync credential; reset or enter it again")
    }

    @Synchronized
    internal fun write(key: String, value: String) {
        try {
            val protected = protectedKey(key)
            if (value.isEmpty()) {
                // KMK -->
                preferences.commitCredentials(protected to null, key to null)
                // KMK <--
                runCatching { SyncAndroidKeyStore.delete(alias(key)) }
                return
            }
            // Explicit new input may replace a missing key; reads never create a key.
            val encrypted = SyncCredentialCipher.seal(
                SyncAndroidKeyStore.key(alias(key), allowCreate = true),
                value.toByteArray(Charsets.UTF_8),
                key,
            )
            // KMK -->
            preferences.commitCredentials(protected to encrypted, key to null)
            // KMK <--
        } catch (_: Exception) {
            throw IllegalStateException("Unable to persist sync credential")
        }
    }

    // KMK -->
    /** Prepare all secrets first. An imported endpoint must never inherit this device's credential. */
    @Synchronized
    internal fun restoreConnection(values: Map<String, String>, service: Int?, revision: Pair<String, String>) {
        val changes = mutableListOf<Pair<String, String?>>(revision)
        fun prepare(secret: String, vararg fields: String) {
            if (secret !in values && fields.none(values::containsKey)) return
            // Missing fields in the originating profile use their defaults, including an empty secret.
            for (field in fields) changes += field to values[field]
            val value = values[secret].orEmpty()
            val encrypted = if (value.isEmpty()) {
                null
            } else {
                SyncCredentialCipher.seal(
                    SyncAndroidKeyStore.key(alias(secret), allowCreate = true),
                    value.toByteArray(Charsets.UTF_8),
                    secret,
                )
            }
            changes += protectedKey(secret) to encrypted
            changes += secret to null
        }
        prepare(API_KEY, "connection_sync_client_host")
        prepare(DAV_PASSWORD, "connection_webdav_url", "connection_webdav_username", "connection_webdav_folder")
        preferences.commitCredentials(*changes.toTypedArray(), service = service)
    }
    // KMK <--

    @Synchronized
    internal fun migrate(key: String) {
        if (!preferences.contains(protectedKey(key)) && preferences.contains(key)) {
            write(key, preferences.getString(key, "").orEmpty())
        }
    }

    internal fun preference(store: PreferenceStore, key: String): Preference<String> {
        val legacy = store.getString(key, "")
        val protected = store.getString(protectedKey(key), "")
        return object : Preference<String> by legacy {
            override fun get() = read(key)
            override fun set(value: String) = write(key, value)
            override fun delete() = write(key, "")
            override fun isSet() = preferences.contains(protectedKey(key)) || preferences.contains(key)
            override fun changes(): Flow<String> =
                combine(legacy.changes(), protected.changes()) { _, _ -> get() }.distinctUntilChanged()
            override fun stateIn(scope: CoroutineScope): StateFlow<String> =
                changes().stateIn(scope, SharingStarted.Eagerly, get())
        }
    }
}
