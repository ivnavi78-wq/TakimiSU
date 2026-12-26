package eu.kanade.tachiyomi.ui.libraryUpdateError

import eu.kanade.presentation.libraryUpdateError.components.LibraryUpdateErrorUiModel
import eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage

// KMK -->
class LibraryErrorSelectionTest {
    @Test
    fun `same source repair only searches obsolete URLs and excludes login prompts`() {
        val obsolete = listOf("Серия со старого API/URL", "Old API/URL", "URL серии изменился", "HTTP 404", "HTTP 410")
        val missing = "Источник не найден"
        val messages = obsolete + missing + listOf("HTTP 404. Войдите в аккаунт", "Old API/URL. Login required", "HTTP 451", "timeout")
        fun selected(scope: RepairScope) = messages.filter { scope.accepts(RadarErrorPolicy.repairCategory(it)) }

        assertEquals(obsolete, selected(RepairScope.SAME_SOURCE_ONLY))
        assertEquals(obsolete + missing, selected(RepairScope.DEFAULT))
        assertEquals(messages, selected(RepairScope.INCLUDE_TEMPORARY))
    }

    @Test
    fun `mixed source actions separate access errors from obsolete URLs and skip unrelated failures`() {
        val messages = listOf("HTTP 404. Войдите в аккаунт", "HTTP 401", "Серия со старого API/URL", "HTTP 404", "HTTP 451", "timeout")
            .mapIndexed { i, text -> LibraryUpdateErrorMessage(i.toLong(), text) }
        val items = messages.map { (id, _) ->
            val error = LibraryUpdateErrorWithRelations(id, "Fixture", 8, true, null, 0, id, id, 0)
            LibraryUpdateErrorItem(error, "Fixture", false, mangaCover = mockk())
        }
        val state = LibraryUpdateErrorScreenState(items = items, messages = messages)
        val hint = "HTTP 404 · Open Radar"
        val models = state.getUiModel(emptySet(), "Unknown", hint)
        val header = models.first() as LibraryUpdateErrorUiModel.Header
        assertSame(header, (models[1] as LibraryUpdateErrorUiModel.Actions).header)
        assertEquals(1, state.getUiModel(setOf(8L), "Unknown", hint).size)
        assertEquals(listOf(items[1]), header.login)
        assertEquals(hint, models.filterIsInstance<LibraryUpdateErrorUiModel.Item>().first().detail)
        val grouped = state.copy(bySource = false).getUiModel(emptySet(), "Unknown", hint)
        val notFound = grouped.first() as LibraryUpdateErrorUiModel.Header
        assertEquals(hint, notFound.errorMessage)
        assertEquals(emptyList<LibraryUpdateErrorItem>(), notFound.login)
        assertEquals(emptyList<LibraryUpdateErrorItem>(), notFound.repair)
        assertEquals("Fixture", grouped.filterIsInstance<LibraryUpdateErrorUiModel.Item>().first().detail)
        assertEquals(items.slice(2..3), header.repair)
        assertEquals(items, header.entries)
    }

    @Test
    fun `an upsert under the same id invalidates old selection and stale taps`() {
        val first = LibraryUpdateErrorWithRelations(101, "Fixture", 7, true, null, 0, 4, 50, 1000)
        val second = first.copy(mangaId = 102, errorId = 5)
        val current = listOf(first, second).map { LibraryUpdateErrorItem(it, "Fixture", true, mangaCover = mockk()) }
        val selected = LibraryUpdateErrorScreenState(items = current)
        val changed = listOf(first.copy(messageId = 51), first.copy(lastUpdate = 1001), first.copy(mangaId = 103))
        for (replacement in changed) {
            val rows = listOf(current[1].copy(selected = false), current[0].copy(error = replacement))
            val updated = selected.withRows(rows, emptyList())
            assertEquals(listOf(second), updated.selected.map { it.error })
            assertSame(updated, updated.withSelection(first.snapshot(), true, true))
            assertEquals(2, updated.withSelection(replacement.snapshot(), true, false).selected.size)
        }
    }

    @Test
    fun `live removals and regrouping cannot redirect range selection to stale rows`() {
        val items = (1L..6L).map { id ->
            val error = LibraryUpdateErrorWithRelations(id, "Fixture", id % 2, false, null, 0, id, 1, 0)
            LibraryUpdateErrorItem(error, "Fixture", false)
        }
        val state = LibraryUpdateErrorScreenState(items = items)
            .withSelection(items[2].error.snapshot(), true, false).withSelection(items.first().error.snapshot(), true, true)
        assertEquals(listOf(1L, 2L, 3L), state.selected.map { it.error.errorId })
        assertSame(items[2].mangaCover, state.selected.last().mangaCover)
        val regrouped = state.copy(items = state.items.drop(2).reversed(), bySource = false)
        assertSame(regrouped, regrouped.withSelection(items.first().error.snapshot(), true, true))
        assertEquals(listOf(5L, 4L, 3L), regrouped.withSelection(items[4].error.snapshot(), true, true).selected.map { it.error.errorId })
    }
}
// KMK <--
