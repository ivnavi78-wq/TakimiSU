package tachiyomi.domain.history.interactor

import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository

class UpsertHistory(
    private val historyRepository: HistoryRepository,
) {

    suspend fun copyReadTimestamps(historyUpdates: List<HistoryUpdate>) {
        historyRepository.copyReadTimestamps(historyUpdates)
    }

    suspend fun recordReadingSession(session: HistoryUpdate) {
        historyRepository.recordReadingSession(session)
    }

    suspend fun await(historyUpdate: HistoryUpdate) {
        historyRepository.upsertHistory(historyUpdate)
    }

    // SY -->
    suspend fun awaitAll(historyUpdates: List<HistoryUpdate>) {
        historyRepository.upsertHistory(historyUpdates)
    }
    // SY <--
}
