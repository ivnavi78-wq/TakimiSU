package tachiyomi.domain.manga.interactor

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository

class GetMangaStrictTest {
    private val repository = mockk<MangaRepository>()
    private val interactor = GetManga(repository)

    @Test
    fun `strict read distinguishes missing manga from database failure`() = runTest {
        coEvery { repository.getMangaByIdOrNull(1L) } returns null
        check(interactor.awaitStrict(1L) == null)
        val manga = Manga.create().copy(id = 1L)
        coEvery { repository.getMangaByIdOrNull(1L) } returns manga
        check(interactor.awaitStrict(1L) == manga)
        val failure = IllegalStateException("fixture database failure")
        coEvery { repository.getMangaByIdOrNull(1L) } throws failure
        check(runCatching { interactor.awaitStrict(1L) }.exceptionOrNull() === failure)
    }

    @Test
    fun `both read paths propagate cancellation`() = runTest {
        val cancellation = CancellationException("fixture")
        coEvery { repository.getMangaByIdOrNull(1L) } throws cancellation
        check(runCatching { interactor.awaitStrict(1L) }.exceptionOrNull() === cancellation)
        check(runCatching { interactor.await(1L) }.exceptionOrNull() === cancellation)
    }
}
