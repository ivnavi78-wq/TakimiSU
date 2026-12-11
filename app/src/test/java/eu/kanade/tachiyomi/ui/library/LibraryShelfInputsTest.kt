package eu.kanade.tachiyomi.ui.library

import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga

// KMK -->
class LibraryShelfInputsTest {
    @Test
    fun `cover and scheduling changes keep shelf order while reading and membership changes invalidate it`() {
        val book = Manga.create().copy(id = 42, ogTitle = "A")
        val row = LibraryManga(book, listOf(1L), 5, 1, 0, 0, 0, 10, 11, 12)
        val item = LibraryItem(row, sourceManager = mockk())
        val fresh = item.copy(libraryManga = row.copy(manga = book.copy(coverLastModified = 3, nextUpdate = 4000, version = 4)))
        assertTrue(item.sameShelfInputs(fresh))
        assertFalse(item.sameShelfInputs(item.copy(libraryManga = row.copy(readCount = 2))))
        assertFalse(item.sameShelfInputs(item.copy(libraryManga = row.copy(categories = listOf(2L)))))
        assertFalse(item.sameShelfInputs(item.copy(libraryManga = row.copy(manga = book.copy(ogTitle = "B")))))
    }
}
// KMK <--
