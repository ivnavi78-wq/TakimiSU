package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupPreferencePolicy
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.preferenceKey
import eu.kanade.tachiyomi.source.sourcePreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class PreferenceBackupCreator(
    private val sourceManager: SourceManager = Injekt.get(),
    private val preferenceStore: PreferenceStore = Injekt.get(),
    private val syncPreferences: () -> SyncPreferences = { Injekt.get() },
) {

    fun createApp(includePrivatePreferences: Boolean, forSync: Boolean = false): List<BackupPreference> {
        val portable = preferenceStore.getAll()
            .filterKeys { BackupPreferencePolicy.allowApp(it, includePrivatePreferences, forSync) }
        // Never export device-bound ciphertext; only an explicitly private manual backup
        // carries the existing portable plaintext credential keys.
        val secrets = if (includePrivatePreferences && !forSync) {
            syncPreferences().exportConnectionSecrets()
        } else {
            emptyMap()
        }
        return (portable + secrets).toBackupPreferences()
    }

    // KMK -->
    suspend fun createSource(includePrivatePreferences: Boolean, enabled: Boolean = true): List<BackupSourcePreferences> {
        if (!enabled) return emptyList()
        // A ready profile may genuinely have no extensions. A timed-out profile must not
        // replace a good archive or upload an incomplete snapshot as a successful export.
        val ready = withTimeoutOrNull(15_000L) { sourceManager.isInitialized.first { it } }
        check(ready == true) { "Source initialization timed out" }
        // KMK <--
        return sourceManager.getAll()
            .filterIsInstance<ConfigurableSource>()
            .map {
                BackupSourcePreferences(
                    it.preferenceKey(),
                    // KMK --> Apply the same typed policy used for merged and inbound snapshots.
                    it.sourcePreferences().all.toBackupPreferences()
                        .filter { pref -> BackupPreferencePolicy.allowSource(pref, includePrivatePreferences) },
                    // KMK <--
                )
            }
            .filter { it.prefs.isNotEmpty() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, *>.toBackupPreferences(): List<BackupPreference> {
        return this
            .mapNotNull { (key, value) ->
                when (value) {
                    is Int -> BackupPreference(key, IntPreferenceValue(value))
                    is Long -> BackupPreference(key, LongPreferenceValue(value))
                    is Float -> BackupPreference(key, FloatPreferenceValue(value))
                    is String -> BackupPreference(key, StringPreferenceValue(value))
                    is Boolean -> BackupPreference(key, BooleanPreferenceValue(value))
                    is Set<*> -> (value as? Set<String>)?.let {
                        BackupPreference(key, StringSetPreferenceValue(it))
                    }
                    else -> null
                }
            }
    }
}
