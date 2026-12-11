package eu.kanade.tachiyomi.ui.libraryUpdateError

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateErrorWithRelations

// KMK -->
class LibraryErrorSelectionTest {
    @Test
    fun `live removals and regrouping cannot redirect range selection to stale rows`() {
        val items = (1L..6L).map { id ->
            val error = LibraryUpdateErrorWithRelations(id, "Fixture", id % 2, false, null, 0, id, 1, 0)
            LibraryUpdateErrorItem(error, "Fixture", false)
        }
        val state = LibraryUpdateErrorScreenState(items = items)
            .withSelection(3, true, false).withSelection(1, true, true)
        assertEquals(listOf(1L, 2L, 3L), state.selected.map { it.error.errorId })
        assertSame(items[2].mangaCover, state.selected.last().mangaCover)
        val regrouped = state.copy(items = state.items.drop(2).reversed(), bySource = false)
        assertSame(regrouped, regrouped.withSelection(1, true, true))
        assertEquals(listOf(5L, 4L, 3L), regrouped.withSelection(5, true, true).selected.map { it.error.errorId })
    }
}
// KMK <--
