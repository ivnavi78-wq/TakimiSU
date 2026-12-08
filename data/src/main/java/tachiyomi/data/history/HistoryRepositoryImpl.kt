package tachiyomi.data.history

import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga

class HistoryRepositoryImpl(
    private val handler: DatabaseHandler,
) : HistoryRepository {

    override fun getHistory(
        query: String,
        // KMK -->
        unfinishedManga: Boolean?,
        unfinishedChapter: Boolean?,
        nonLibraryEntries: Boolean?,
        // KMK <--
    ): Flow<List<HistoryWithRelations>> {
        return handler.subscribeToList {
            historyViewQueries.history(
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                unfinishedManga?.toLong(),
                unfinishedChapter,
                nonLibraryEntries,
                // KMK <--
                query,
                HistoryMapper::mapHistoryWithRelations,
            )
        }
    }

    override suspend fun getLastHistory(): HistoryWithRelations? {
        return handler.awaitOneOrNull {
            historyViewQueries.getLatestHistory(
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                HistoryMapper::mapHistoryWithRelations,
            )
        }
    }

    override suspend fun getTotalReadDuration(): Long {
        return handler.awaitOne { historyQueries.getReadDuration() }
    }

    override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
        return handler.awaitList { historyQueries.getHistoryByMangaId(mangaId, HistoryMapper::mapHistory) }
    }

    // KMK -->
    override suspend fun resetHistory(historyIds: List<Long>) {
        try {
            handler.await { historyQueries.resetHistoryByIds(historyIds) }
            // KMK <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    // KMK -->
    override suspend fun resetHistoryByMangaIds(mangaIds: List<Long>) {
        try {
            handler.await { historyQueries.resetHistoryByMangaIds(mangaIds) }
            // KMK <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun deleteAllHistory(): Boolean {
        return try {
            handler.await { historyQueries.removeAllHistory() }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun copyReadTimestamps(historyUpdates: List<HistoryUpdate>) {
        if (historyUpdates.isEmpty()) return
        handler.await(true) {
            historyUpdates.forEach { update ->
                historyQueries.copyReadTimestamp(update.chapterId, update.readAt)
            }
        }
    }

    override suspend fun recordReadingSession(session: HistoryUpdate) {
        if (session.chapterId <= 0L || session.readAt.time <= 0L || session.sessionReadDuration <= 0L) return
        val id = requireNotNull(session.sessionId) { "Actual session requires a stable identity" }
        handler.await(inTransaction = true) {
            val existing = historyQueries.getReadingSessionById(id).executeAsOneOrNull()
            if (existing != null) {
                check(existing.chapter_id == session.chapterId &&
                    existing.ended_at_millis == session.readAt.time &&
                    existing.duration_millis == session.sessionReadDuration
                ) { "Conflicting reading session identity" }
                return@await
            }
            historyQueries.upsert(session.chapterId, session.readAt, session.sessionReadDuration)
            historyQueries.insertReadingSession(session.chapterId, id, session.readAt.time, session.sessionReadDuration)
        }
    }

    override suspend fun getAllReadingSessions(): List<HistoryUpdate> = handler.await {
        historyQueries.getAllReadingSessions().executeAsList().map {
            HistoryUpdate(it.chapter_id, java.util.Date(it.ended_at_millis), it.duration_millis, it.session_id)
        }
    }

    override suspend fun getReadingSessions(mangaIds: Set<Long>): List<HistoryUpdate> {
        if (mangaIds.isEmpty()) return emptyList()
        return handler.await(inTransaction = true) {
            mangaIds.chunked(500).flatMap { ids ->
                historyQueries.getReadingSessions(ids).executeAsList().map {
                    HistoryUpdate(it.chapter_id, java.util.Date(it.ended_at_millis), it.duration_millis, it.session_id)
                }
            }
        }
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        try {
            handler.await {
                historyQueries.upsert(
                    historyUpdate.chapterId,
                    historyUpdate.readAt,
                    historyUpdate.sessionReadDuration,
                )
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    // SY -->
    override suspend fun upsertHistory(historyUpdates: List<HistoryUpdate>) {
        try {
            handler.await(true) {
                historyUpdates.forEach { historyUpdate ->
                    historyQueries.upsert(
                        historyUpdate.chapterId,
                        historyUpdate.readAt,
                        historyUpdate.sessionReadDuration,
                    )
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // SY <--
}
