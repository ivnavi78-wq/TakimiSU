package tachiyomi.domain.history.interactor

import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository

class UpsertHistory(
    private val historyRepository: HistoryRepository,
) {

    // KMK -->
    suspend fun copyReadTimestamps(historyUpdates: List<HistoryUpdate>): List<HistoryUpdate> =
        historyRepository.copyReadTimestamps(historyUpdates)
    // KMK <--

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
