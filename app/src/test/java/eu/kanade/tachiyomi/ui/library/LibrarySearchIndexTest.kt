package eu.kanade.tachiyomi.ui.library

import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

// KMK -->
class LibrarySearchIndexTest {
    private val manager = mockk<SourceManager>()
    private val index = LibrarySearchIndex()

    private fun item(id: Long, title: String, description: String? = null, author: String? = null): LibraryItem {
        val manga = Manga.create().copy(id = id, ogTitle = title, ogDescription = description, ogAuthor = author)
        return LibraryItem(LibraryManga(manga, listOf(1), 0, 0, 0, 0, 0, 0, 0, 0), sourceManager = manager)
    }

    @Test
    fun `title alias note author and synopsis preserve relevance and word boundaries`() = runBlocking {
        val books = listOf(
            item(1, "A", "Он нашёл клинок"),
            item(2, "B", author = "Клинок"),
            item(3, "C"),
            item(4, "D", "Синонимы: Клинок"),
            item(5, "Чужой клинок"),
            item(6, "Клинок"),
            item(7, "E", "подклинок"),
        )
        val ranked = index.search(books, "клиНОК", setOf(3), emptyMap()) { "" }
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L, 1L), ranked.map { it.id })
        assertEquals(listOf(6L, 5L, 4L, 2L), index.search(books, "кли", emptySet(), emptyMap()) { "" }.map { it.id })
    }

    @Test
    fun `current items replace cached results even when only the badge changes`() = runBlocking {
        val old = item(5, "Пёс", "Другие названия: Секрет")
        val fresh = old.copy(downloadCount = 3)
        val edited = item(5, "Рыцарь", "Другие названия: Закат")
        suspend fun find(row: LibraryItem, query: String) = index.search(listOf(row), query, emptySet(), emptyMap()) { "" }
        assertSame(old, find(old, "пес").single())
        assertSame(fresh, find(fresh, "секрет").single())
        assertTrue(find(edited, "секрет").isEmpty())
        assertTrue(find(edited, "пес").isEmpty())
        assertSame(edited, find(edited, "закат").single())
    }

    @Test
    fun `changing notes radar override or source name invalidates only the relevant match`() = runBlocking {
        val books = listOf(item(1, "A"), item(2, "B"))
        var calls = 0
        suspend fun find(notes: Set<Long>, radar: Map<Long, String>, source: String = "") =
            index.search(books, "дракон", notes, radar) {
                calls++
                source
            }.map { it.id }
        assertEquals(listOf(1L, 2L), find(setOf(2), mapOf(1L to "Дракон")))
        assertEquals(listOf(2L), find(emptySet(), mapOf(2L to "Дракон")))
        assertTrue(find(emptySet(), emptyMap()).isEmpty())
        assertEquals(listOf(1L, 2L), find(emptySet(), emptyMap(), "Дракон"))
        assertEquals(4, calls)
    }

    @Test
    fun `compact and fuzzy fallback preserve numbers and include titles outside the cache budget`() = runBlocking {
        val books = List(4100) { item(it.toLong(), "Фон") } + listOf(
            item(4200, "Dragon Walker"),
            item(4201, "Dragonwalker"),
            item(4202, "Dragonwalker 2"),
        )
        suspend fun find(query: String) = index.search(books, query, emptySet(), emptyMap()) { "" }.map { it.id }
        assertEquals(listOf(4201L, 4202L, 4200L), find("dragonwalker"))
        assertEquals(listOf(4201L), find("dragonwalkar"))
        assertEquals(listOf(4201L), find("dragonwalkar"))
    }
}
// KMK <--
