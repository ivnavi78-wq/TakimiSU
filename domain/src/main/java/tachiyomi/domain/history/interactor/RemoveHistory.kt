package tachiyomi.domain.history.interactor

import tachiyomi.domain.history.repository.HistoryRepository

class RemoveHistory(
    private val repository: HistoryRepository,
) {

    suspend fun awaitAll(): Boolean {
        return repository.deleteAllHistory()
    }

    // KMK -->
    suspend fun await(historyIds: List<Long>): Boolean = repository.resetHistory(historyIds)

    suspend fun awaitManga(mangaIds: List<Long>): Boolean = repository.resetHistoryByMangaIds(mangaIds)

    // A duplicate being moved to its surviving owner is not a request to suppress syncing.
    suspend fun removeDuplicates(historyIds: List<Long>): Boolean =
        repository.resetHistory(historyIds, userInitiated = false)
    // KMK <--
}
