package eu.kanade.tachiyomi.data.backup.restore

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

// KMK -->
/**
 * One disk commit for related primitive preferences, including metadata held by several stores.
 * The caller holds those stores' mutation locks until all cache updates have been published.
 */
internal class RestorePreferenceBatch(private val store: AndroidPreferenceStore) : PreferenceStore by store {
    private val plan = RestorePreferencePlan(store.getAll())
    private val writes = mutableListOf<SharedPreferences.Editor.() -> Unit>()
    private val publish = mutableListOf<() -> Unit>()
    val size get() = writes.size
    var rollbackFailed = false
        private set

    fun <T> stage(pref: Preference<T>, value: T, onCommit: () -> Unit = {}): Boolean {
        if (pref !is AndroidPreference<T> || value == null || !plan.stage(pref.key(), value)) return false
        writes.add(pref.write(pref.key(), value))
        publish += onCommit
        return true
    }

    fun commit(): Boolean {
        if (writes.isEmpty()) return true
        if (!plan.canCommit(store.getAll())) return false
        var committed = false
        try {
            committed = store.commitRestoredPreferences(writes)
        } finally {
            // Android may publish to memory even when the disk write returns false or throws.
            if (!committed) rollbackFailed = !undoOwnChanges()
        }
        if (committed) publish.forEach { it() }
        return committed
    }

    internal fun undoOwnChanges(): Boolean = try {
        val owned = plan.rollbackValues(store.getAll())
        owned.isEmpty() || store.commitRestoredPreferences(
            owned.map { (key, original) ->
                {
                    when (original) {
                        null -> remove(key)
                        is String -> putString(key, original)
                        is Int -> putInt(key, original)
                        is Boolean -> putBoolean(key, original)
                        is Long -> putLong(key, original)
                        is Float -> putFloat(key, original)
                        is Set<*> -> putStringSet(key, original.filterIsInstance<String>().toSet())
                    }
                }
            },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

/** Standalone imports still commit synchronously. Portable restore defers cache updates until the shared commit. */
internal fun <T> PreferenceStore.commitMetadata(pref: Preference<T>, value: T, onCommit: () -> Unit): Boolean {
    if (this is RestorePreferenceBatch) return stage(pref, value, onCommit)
    if (pref !is AndroidPreference<T> || !pref.setCommitted(value)) return false
    onCommit()
    return true
}
// KMK <--
