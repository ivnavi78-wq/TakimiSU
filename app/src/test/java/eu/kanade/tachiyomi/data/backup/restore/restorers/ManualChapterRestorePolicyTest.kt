package eu.kanade.tachiyomi.data.backup.restore.restorers

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ManualChapterRestorePolicyTest {
    private val chapter = Chapter.create().copy(url = "/duplicate", name = "Chapter 1", read = true)
    private val other = chapter.copy(read = false, bookmark = true)

    @Test
    fun `identical multiset ignores database identity and order`() {
        assertTrue(
            ManualChapterRestorePolicy.sameRows(
                listOf(chapter, other, chapter),
                listOf(other.copy(id = 1), chapter.copy(id = 2, mangaId = 5), chapter.copy(id = 3, lastModifiedAt = 100)),
            ),
        )
    }

    @Test
    fun `different multiplicity or user state is not a no-op`() {
        assertFalse(ManualChapterRestorePolicy.sameRows(listOf(chapter, other), listOf(chapter, chapter)))
        assertFalse(ManualChapterRestorePolicy.sameRows(listOf(chapter, chapter), listOf(chapter)))
        assertFalse(ManualChapterRestorePolicy.sameRows(listOf(chapter), listOf(chapter.copy(lastPageRead = 3))))
        // KMK -->
        assertFalse(ManualChapterRestorePolicy.sameRows(listOf(chapter), listOf(chapter.copy(bookmarkVersion = 2L))))
        // KMK <--
    }
}
