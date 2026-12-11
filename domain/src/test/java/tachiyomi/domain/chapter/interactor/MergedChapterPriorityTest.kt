package tachiyomi.domain.chapter.interactor

import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.MergedMangaReference

class MergedChapterPriorityTest {

    @Test
    fun `lower priority releases anchor at the first higher priority copy`() = runTest {
        val repository = mockk<ChapterRepository>()
        val references = mockk<GetMergedReferencesById>()
        val primary = reference(11, 0)
        val secondary = reference(12, 1)
        val merge = reference(10, 2, MERGED_SOURCE_ID)
        coEvery { references.await(10) } returns listOf(secondary, merge, primary)
        val chapters = listOf(
            chapter(1, 12, 0.0),
            chapter(2, 12, 0.5),
            chapter(3, 12, -1.0),
            chapter(4, 11, -0.0),
            chapter(5, 11, 0.0),
            chapter(6, 11, 2.0),
        )
        coEvery { repository.getMergedChapterByMangaId(10, false) } returns chapters

        val result = GetMergedChaptersByMangaId(repository, references).await(10)
        result.map { it.id } shouldBe listOf(4L, 2L, 3L, 5L, 6L)
        result.map { it.sourceOrder } shouldBe listOf(0L, 1L, 2L, 3L, 4L)
    }

    private fun reference(id: Long, priority: Int, source: Long = 20L) = mockk<MergedMangaReference> {
        every { mangaId } returns id
        every { mangaSourceId } returns source
        every { chapterPriority } returns priority
        every { chapterSortMode } returns MergedMangaReference.CHAPTER_SORT_PRIORITY
    }

    private fun chapter(id: Long, owner: Long, number: Double) = Chapter.create().copy(
        id = id,
        mangaId = owner,
        chapterNumber = number,
    )
}
