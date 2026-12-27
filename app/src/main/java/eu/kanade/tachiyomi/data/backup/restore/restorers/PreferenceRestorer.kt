package eu.kanade.tachiyomi.data.backup.restore.restorers

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncSecretStore
import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.FloatPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.LongPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.updater.AppUpdateJob
import eu.kanade.tachiyomi.source.sourcePreferences
import exh.EXHMigrations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import logcat.LogPriority
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class PreferenceRestorer(
    private val context: Context,
    private val getCategories: GetCategories = Injekt.get(),
    private val preferenceStore: PreferenceStore = Injekt.get(),
    private val syncPreferences: () -> SyncPreferences = { Injekt.get() },
) {
    suspend fun restoreApp(
        preferences: List<BackupPreference>,
        backupCategories: List<BackupCategory>?,
    ): Int = restorePreferences(
        preferences,
        preferenceStore,
        backupCategories,
        restoreAppSecrets = true,
    )

    suspend fun rescheduleTasks(awaitLibrarySchedule: Boolean) {
        val operation = LibraryUpdateJob.setupTask(context)
        BackupCreateJob.setupTask(context)
        AppUpdateJob.setupTask(context)
        if (awaitLibrarySchedule) operation.result.await()
    }

    suspend fun restoreSource(preferences: List<BackupSourcePreferences>): Int {
        var failures = 0
        preferences.forEach {
            currentCoroutineContext().ensureActive()
            // KMK --> An extension backup may only name a ConfigurableSource preference file.
            val id = it.sourceKey.removePrefix("source_").toLongOrNull()
            if (id == null || it.sourceKey != "source_$id") {
                failures++
                return@forEach
            }
            // KMK <--
            val sourcePrefs = AndroidPreferenceStore(context, sourcePreferences(it.sourceKey))
            failures += restorePreferences(it.prefs, sourcePrefs)
        }
        return failures
    }

    private suspend fun restorePreferences(
        toRestore: List<BackupPreference>,
        preferenceStore: PreferenceStore,
        backupCategories: List<BackupCategory>? = null,
        restoreAppSecrets: Boolean = false,
    ): Int {
        val allCategories = if (backupCategories != null) getCategories.await() else emptyList()
        // KMK -->
        val categoriesByName = allCategories.filterNot(Category::isSystemCategory).groupBy { it.name }
            .mapNotNull { (name, rows) -> rows.singleOrNull()?.let { name to it } }.toMap()
        val backupCategoriesById = BackupCategorySnapshotPolicy.preferenceOwners(backupCategories.orEmpty())
        fun categoryId(id: String): String? {
            if (id == Category.UNCATEGORIZED_ID.toString()) return id
            return backupCategoriesById[id]?.let { categoriesByName[it.name]?.id?.toString() }
        }
        val connectionKeys = SyncSecretStore.portableKeys + setOf(
            "sync_service",
            "connection_webdav_url",
            "connection_webdav_username",
            "connection_webdav_folder",
            "connection_sync_client_host",
        )
        val connection = if (restoreAppSecrets) toRestore.filter { it.key in connectionKeys } else emptyList()
        // KMK <--
        val prefs = preferenceStore.getAll()
        // KMK --> Stage one editor per file. A successful in-memory apply can be lost at worker exit.
        val writes = mutableListOf<SharedPreferences.Editor.() -> Unit>()
        fun <T> Preference<T>.stage(value: T) {
            if (this is AndroidPreference<T> && preferenceStore is AndroidPreferenceStore) {
                writes.add(write(key(), value))
            } else {
                set(value)
            }
        }
        val categoryKeys = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys
        // KMK <--
        var failures = 0
        toRestore.forEach { (key, value) ->
            currentCoroutineContext().ensureActive()
            try {
                if (restoreAppSecrets && key in connectionKeys) return@forEach
                when (value) {
                    is IntPreferenceValue -> {
                        if (prefs[key] is Int?) {
                            val newValue = if (key == LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY) {
                                if (value.value == -1) -1 else categoryId(value.value.toString())?.toIntOrNull()
                            } else {
                                value.value
                            }

                            newValue?.let { preferenceStore.getInt(key).stage(it) }
                        }
                    }
                    is LongPreferenceValue -> {
                        if (prefs[key] is Long?) {
                            preferenceStore.getLong(key).stage(value.value)
                        }
                    }
                    is FloatPreferenceValue -> {
                        if (prefs[key] is Float?) {
                            preferenceStore.getFloat(key).stage(value.value)
                        }
                    }
                    is StringPreferenceValue -> {
                        if (prefs[key] is String?) {
                            preferenceStore.getString(key).stage(value.value)
                        }
                    }
                    is BooleanPreferenceValue -> {
                        if (prefs[key] is Boolean?) {
                            preferenceStore.getBoolean(key).stage(value.value)
                        }
                    }
                    // KMK -->
                    is StringSetPreferenceValue -> {
                        if (prefs[key] is Set<*>?) {
                            val pref = preferenceStore.getStringSet(key)
                            when (key) {
                                in categoryKeys -> {
                                    val ids = value.value.mapNotNull(::categoryId)
                                    if (ids.isNotEmpty()) pref.stage(pref.get() + ids)
                                }
                                SourcePreferences.PINNED_SOURCES_PREF_KEY -> {
                                    if (value.value.isNotEmpty()) pref.stage(EXHMigrations.migrateSourceIds(value.value))
                                }
                                else -> pref.stage(value.value)
                            }
                        }
                    }
                    // KMK <--
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failures++
                logcat(LogPriority.WARN) { "Failed to restore preference" }
            }
        }
        // KMK -->
        currentCoroutineContext().ensureActive()
        if (connection.isNotEmpty()) {
            try {
                val fields = connection.associate { it.key to it.value }
                require(fields.size == connection.size)
                val service = fields["sync_service"]?.let { (it as IntPreferenceValue).value }
                val values = (fields - "sync_service").mapValues { (_, value) -> (value as StringPreferenceValue).value }
                syncPreferences().restoreConnection(values, service)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failures += connection.size
                logcat(LogPriority.WARN) { "Failed to restore sync configuration" }
            }
        }
        if (writes.isNotEmpty() && preferenceStore is AndroidPreferenceStore) {
            try {
                if (!preferenceStore.commitRestoredPreferences(writes)) failures += writes.size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failures += writes.size
                logcat(LogPriority.WARN) { "Failed to commit restored settings" }
            }
        }
        // KMK <--
        return failures
    }
}
