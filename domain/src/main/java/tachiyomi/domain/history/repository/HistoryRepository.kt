package tachiyomi.domain.history.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations

interface HistoryRepository {

    fun getHistory(
        query: String,
        // KMK -->
        unfinishedManga: Boolean?,
        unfinishedChapter: Boolean?,
        nonLibraryEntries: Boolean?,
        // KMK <--
    ): Flow<List<HistoryWithRelations>>

    suspend fun getLastHistory(): HistoryWithRelations?

    suspend fun getTotalReadDuration(): Long

    suspend fun getHistoryByMangaId(mangaId: Long): List<History>

    // KMK -->
    /** Internal duplicate consolidation must not suppress subsequent sync history. */
    suspend fun resetHistory(historyIds: List<Long>, userInitiated: Boolean = true): Boolean

    suspend fun resetHistoryByMangaIds(mangaIds: List<Long>): Boolean
    // KMK <--

    suspend fun deleteAllHistory(): Boolean

    // KMK -->
    /** Returns just the rows accepted by this device's clear times, for migration verification. */
    suspend fun copyReadTimestamps(historyUpdates: List<HistoryUpdate>): List<HistoryUpdate>
    // KMK <--

    suspend fun recordReadingSession(session: HistoryUpdate) = upsertHistory(session)

    suspend fun getReadingSessions(mangaIds: Set<Long>): List<HistoryUpdate> = emptyList()

    suspend fun getAllReadingSessions(): List<HistoryUpdate> = emptyList()

    suspend fun upsertHistory(historyUpdate: HistoryUpdate)

    // SY -->
    suspend fun upsertHistory(historyUpdates: List<HistoryUpdate>)
    // SY <--
}
