package tachiyomi.domain.storage.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.FolderProvider
import java.io.IOException

class StoragePreferences(
    // KMK -->
    folderProvider: FolderProvider,
    preferenceStore: PreferenceStore,
    // KMK <--
) {
    // KMK -->
    private val directory = preferenceStore.getString(Preference.appStateKey("storage_dir"), folderProvider.path())

    fun baseStorageDirectory(): Preference<String> = directory

    data class Location(val uri: String, val accessRevision: Long)

    private val accessRevision = MutableStateFlow(0L)

    fun location() = Location(directory.get(), accessRevision.value)

    fun locations() = combine(directory.changes(), accessRevision, ::Location)
        .distinctUntilChanged()

    // A different directory can already be selected by the time the IO collector starts.
    internal fun changesSince(initial: Location) = locations().dropWhile { it == initial }

    private val selection = Mutex()

    // A force-stop may immediately follow the picker. Do not report success before the root is durable.
    suspend fun selectDirectory(uri: String) = selection.withLock {
        require(uri.isNotBlank())
        val previous = directory.get()
        if (previous == uri) {
            // A renewed grant for the same tree only invalidates in-memory directory handles.
            accessRevision.update { it + 1 }
        } else if (directory is AndroidPreference<String>) {
            withContext(Dispatchers.IO) {
                val wasSet = directory.isSet()
                if (!directory.setCommitted(uri)) {
                    // SharedPreferences changes its memory image even on a failed disk commit.
                    if (wasSet) directory.set(previous) else directory.delete()
                    throw IOException("Storage selection was not saved")
                }
            }
        } else {
            directory.set(uri)
        }
        Unit
    }
    // KMK <--
}
