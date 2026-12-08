package tachiyomi.domain.chapter.interactor

import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository

class GetChaptersByMangaId(
    private val chapterRepository: ChapterRepository,
) {

    // Integrity-sensitive operations must distinguish an empty list from a failed read.
    suspend fun awaitStrict(mangaId: Long, applyFilter: Boolean = false): List<Chapter> =
        chapterRepository.getChapterByMangaId(mangaId, applyFilter)

    suspend fun await(mangaId: Long, applyFilter: Boolean = false): List<Chapter> {
        return try {
            awaitStrict(mangaId, applyFilter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }
}
