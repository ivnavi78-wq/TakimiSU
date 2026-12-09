package eu.kanade.domain.chapter.interactor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.random.Random

class ChapterRefreshUrlIndexTest {
    private data class Row(val id: Int, val url: String)

    @Test
    fun `first existing exact URL and removed ordering are preserved`() {
        val rows = listOf(Row(1, "/a"), Row(2, "/a"), Row(3, "/A"), Row(4, "/old"))
        val index = ChapterRefreshUrlIndex(rows, listOf(Row(5, "/a")), Row::url)
        assertEquals(rows.first(), index.firstExisting("/a"))
        assertEquals(rows[2], index.firstExisting("/A"))
        assertNull(index.firstExisting("/new"))
        assertEquals(rows.drop(2), index.removed)
    }

    @Test
    fun `empty source and empty database preserve legacy matching`() {
        val row = Row(1, "")
        assertEquals(listOf(row), ChapterRefreshUrlIndex(listOf(row), emptyList(), Row::url).removed)
        val index = ChapterRefreshUrlIndex(emptyList(), listOf(row), Row::url)
        assertEquals(emptyList<Row>(), index.removed)
        assertNull(index.firstExisting(""))
    }

    @Test
    fun `indexed matching agrees with old scans on randomized duplicate URLs`() {
        val random = Random(42)
        repeat(100) {
            val existing = List(random.nextInt(0, 100)) { Row(it, "/${random.nextInt(20)}") }
            val incoming = List(random.nextInt(0, 100)) { Row(it, "/${random.nextInt(20)}") }
            val index = ChapterRefreshUrlIndex(existing, incoming, Row::url)
            assertEquals(existing.filterNot { old -> incoming.any { it.url == old.url } }, index.removed)
            for (row in incoming) {
                assertEquals(existing.find { it.url == row.url }, index.firstExisting(row.url))
            }
        }
    }
}
