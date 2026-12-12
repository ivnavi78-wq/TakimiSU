package tachiyomi.domain.storage.service

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.storage.FolderProvider
import java.io.File

// KMK -->
class StoragePreferencesTest {
    @Test
    fun selectionBeforeCollectionIsNotDropped() = runBlocking {
        val fallback = object : FolderProvider {
            override fun directory() = File("/default")
            override fun path() = "file:///default"
        }
        val prefs = StoragePreferences(fallback, InMemoryPreferenceStore())
        val initial = prefs.location()
        val selected = "content://fixture/tree/new"
        withTimeout(5000) {
            prefs.selectDirectory(selected)
            val first = prefs.changesSince(initial).first()
            check(first.uri == selected)
            prefs.selectDirectory(selected)
            val renewed = prefs.changesSince(first).first()
            check(renewed.uri == selected && renewed.accessRevision > first.accessRevision)
            check(runCatching { prefs.selectDirectory("") }.isFailure && prefs.location() == renewed)
            prefs.baseStorageDirectory().delete()
            check(prefs.changesSince(renewed).first().uri == initial.uri)
        }
    }
}
// KMK <--
