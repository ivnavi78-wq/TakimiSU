package tachiyomi.domain.storage.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.FolderProvider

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

    fun selectDirectory(uri: String) {
        require(uri.isNotBlank())
        if (directory.get() == uri) {
            // A renewed grant for the same tree only invalidates in-memory directory handles.
            accessRevision.update { it + 1 }
        } else {
            directory.set(uri)
        }
    }
    // KMK <--
}
