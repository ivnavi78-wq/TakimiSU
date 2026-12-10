package tachiyomi.domain.chapter.interactor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ShouldUpdateDbChapterTest {
    private val checker = ShouldUpdateDbChapter()
    private val saved = Chapter.create().copy(dateUpload = 123L, name = "Chapter 1", read = true)

    @Test
    fun `missing remote date does not force a rewrite`() {
        assertFalse(checker.await(saved, saved.copy(dateUpload = 0L)))
    }

    @Test
    fun `known date and other metadata changes still update`() {
        assertTrue(checker.await(saved, saved.copy(dateUpload = 456L)))
        assertTrue(checker.await(saved, saved.copy(dateUpload = 0L, name = "Chapter 1 revised")))
        assertTrue(checker.await(saved.copy(dateUpload = 0L), saved))
    }
}
