package tachiyomi.domain.chapter.interactor

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository

class GetChaptersByMangaIdTest {
    private val repository = mockk<ChapterRepository>()
    private val interactor = GetChaptersByMangaId(repository)

    @Test
    fun `strict read distinguishes empty result from failure`() = runTest {
        coEvery { repository.getChapterByMangaId(1L, false) } returns emptyList<Chapter>()
        check(interactor.awaitStrict(1L).isEmpty())
        val failure = IllegalStateException("fixture database failure")
        coEvery { repository.getChapterByMangaId(1L, false) } throws failure
        check(runCatching { interactor.awaitStrict(1L) }.exceptionOrNull() === failure)
    }

    @Test
    fun `both read paths propagate cancellation`() = runTest {
        val cancellation = CancellationException("fixture")
        coEvery { repository.getChapterByMangaId(1L, false) } throws cancellation
        check(runCatching { interactor.awaitStrict(1L) }.exceptionOrNull() === cancellation)
        check(runCatching { interactor.await(1L) }.exceptionOrNull() === cancellation)
    }
}
