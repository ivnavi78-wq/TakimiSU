package eu.kanade.tachiyomi.data.backup.restore

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

// KMK -->
class RestoreRecordTest {
    private val base = RestoreRecord(1, "request", "owner", "digest", List(6) { true }, false, emptyList())

    @Test
    fun `replay is bound to one job database snapshot selection and mode`() {
        val saved = base.copy(visited = listOf("categories", "library"))
        val raw = Json.encodeToString(RestoreRecord.serializer(), saved)
        val loaded = Json.decodeFromString(RestoreRecord.serializer(), raw)
        loaded.validateFor(base)
        for (changed in listOf(
            base.copy(request = "other"),
            base.copy(database = "other"),
            base.copy(digest = "other"),
            base.copy(selections = base.selections.drop(1)),
            base.copy(selections = base.selections.dropLast(1) + false),
            base.copy(sync = true),
            base.copy(version = 2),
        )) {
            assertThrows(IllegalStateException::class.java) { loaded.validateFor(changed) }
        }
    }

    @Test
    fun `a skipped duplicated unknown or out of order section cannot be replayed`() {
        for (invalid in listOf(listOf("library"), listOf("categories", "categories"), listOf("categories", "stray"))) {
            assertThrows(IllegalStateException::class.java) { base.copy(visited = invalid).validateFor(base) }
        }
        val partial = base.copy(visited = listOf("categories", "library", "feeds"), retries = setOf("library"))
        partial.validateFor(base)
        assertThrows(IllegalStateException::class.java) { partial.copy(retries = setOf("app_settings")).validateFor(base) }
        val sync = base.copy(sync = true)
        sync.copy(visited = listOf("categories", "feeds", "app_settings", "source_settings", "library")).validateFor(sync)
        val settings = base.copy(selections = listOf(false, false, true, false, false, false))
        settings.copy(visited = listOf("app_settings", "schedule")).validateFor(settings)
        settings.copy(visited = listOf("app_settings", "portable_apply", "schedule")).validateFor(settings)
        assertThrows(IllegalStateException::class.java) { settings.copy(visited = listOf("categories")).validateFor(settings) }
    }
}
// KMK <--
