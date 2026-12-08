package tachiyomi.domain.category.interactor

import logcat.LogPriority
import kotlinx.coroutines.CancellationException
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.repository.MangaRepository

class SetMangaCategories(
    private val mangaRepository: MangaRepository,
) {

    suspend fun awaitIfUnchanged(
        mangaId: Long,
        sourceId: Long,
        url: String,
        expectedCategoryIds: Set<Long>,
        categoryIds: List<Long>,
    ): Boolean = try {
        mangaRepository.setMangaCategoriesIfUnchanged(mangaId, sourceId, url, expectedCategoryIds, categoryIds)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e)
        false
    }

    suspend fun awaitStrict(mangaId: Long, categoryIds: List<Long>) =
        mangaRepository.setMangaCategories(mangaId, categoryIds)

    suspend fun await(mangaId: Long, categoryIds: List<Long>) {
        try {
            awaitStrict(mangaId, categoryIds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
}
