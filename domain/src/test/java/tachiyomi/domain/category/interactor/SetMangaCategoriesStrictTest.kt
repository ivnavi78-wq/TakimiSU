package tachiyomi.domain.category.interactor

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.repository.MangaRepository

class SetMangaCategoriesStrictTest {
    private val repository = mockk<MangaRepository>()
    private val interactor = SetMangaCategories(repository)

    @Test
    fun `strict category write uses the requested ids and propagates failure`() = runTest {
        val ids = listOf(2L, 3L)
        coEvery { repository.setMangaCategories(1L, ids) } returns Unit
        interactor.awaitStrict(1L, ids)
        coVerify(exactly = 1) { repository.setMangaCategories(1L, ids) }
        val failure = IllegalStateException("fixture database failure")
        coEvery { repository.setMangaCategories(1L, ids) } throws failure
        check(runCatching { interactor.awaitStrict(1L, ids) }.exceptionOrNull() === failure)
    }

    @Test
    fun `both category write paths propagate cancellation`() = runTest {
        val ids = listOf(2L)
        val cancellation = CancellationException("fixture")
        coEvery { repository.setMangaCategories(1L, ids) } throws cancellation
        check(runCatching { interactor.awaitStrict(1L, ids) }.exceptionOrNull() === cancellation)
        check(runCatching { interactor.await(1L, ids) }.exceptionOrNull() === cancellation)
    }
}
