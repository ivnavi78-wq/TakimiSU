package eu.kanade.domain.chapter.interactor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterHistoryRelinkPolicy

class ChapterHistoryRelinkPolicyTest {
    private val old = Chapter.create().copy(id = 1, mangaId = 10, url = "/old", name = "Chapter 1", chapterNumber = 1.0, dateUpload = 100, scanlator = "Group")
    private val next = old.copy(id = 2, url = "/new")

    private fun matches(before: List<Chapter> = listOf(old), after: List<Chapter> = listOf(next)) =
        ChapterHistoryRelinkPolicy.resolve(before, after, setOf(1L), setOf(2L))

    @Test
    fun `unique same release with changed URL transfers history`() {
        assertEquals(mapOf(1L to 2L), matches())
    }

    @Test
    fun `number alone or missing publication time cannot establish identity`() {
        listOf(
            next.copy(name = "Other"),
            next.copy(scanlator = "Other"),
            next.copy(dateUpload = 101),
            next.copy(chapterNumber = 2.0),
            next.copy(mangaId = 11),
            next.copy(url = old.url),
        ).forEach { assertEquals(emptyMap<Long, Long>(), matches(after = listOf(it))) }
        assertEquals(emptyMap<Long, Long>(), matches(listOf(old.copy(dateUpload = 0)), listOf(next.copy(dateUpload = 0))))
    }

    @Test
    fun `duplicate release or duplicate URL blocks transfer on either side`() {
        assertEquals(emptyMap<Long, Long>(), matches(before = listOf(old, old.copy(id = 3, url = "/another"))))
        assertEquals(emptyMap<Long, Long>(), matches(after = listOf(next, next.copy(id = 3, url = "/another"))))
        assertEquals(emptyMap<Long, Long>(), matches(before = listOf(old, old.copy(id = 3, name = "Other"))))
        assertEquals(emptyMap<Long, Long>(), matches(after = listOf(next, next.copy(id = 3, name = "Other"))))
    }
}
