package tachiyomi.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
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
    override suspend fun resetHistory(historyIds: List<Long>, userInitiated: Boolean): Boolean {
        if (historyIds.isEmpty()) return true
        return clearHistory {
            val resetAt = System.currentTimeMillis()
            historyIds.distinct().chunked(500).forEach { ids ->
                currentCoroutineContext().ensureActive()
                if (userInitiated) {
                    historyQueries.markHistoryResetByIds(resetAtMillis = resetAt, historyIds = ids)
                }
                historyQueries.resetHistoryByIds(ids)
            }
        }
    }

    override suspend fun resetHistoryByMangaIds(mangaIds: List<Long>): Boolean {
        if (mangaIds.isEmpty()) return true
        return clearHistory {
            val resetAt = System.currentTimeMillis()
            mangaIds.distinct().chunked(500).forEach { ids ->
                currentCoroutineContext().ensureActive()
                historyQueries.markHistoryResetByMangaIds(resetAtMillis = resetAt, mangaIds = ids)
                historyQueries.resetHistoryByMangaIds(ids)
            }
        }
    }

    override suspend fun deleteAllHistory(): Boolean = clearHistory {
        // Includes titles first seen after this clear. Keep stronger cutoffs if the clock moved back.
        val resetAt = System.currentTimeMillis()
        historyQueries.markGlobalHistoryReset(resetAt)
        historyQueries.pruneChapterHistoryResets(resetAt)
        historyQueries.pruneMangaHistoryResets(resetAt)
        historyQueries.removeAllHistory()
    }

    private suspend fun clearHistory(block: suspend Database.() -> Unit): Boolean {
        return try {
            handler.await(inTransaction = true, block = block)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.ERROR) { "History database operation failed" }
            false
        }
    }
    // KMK <--

    // KMK -->
    /** The cutoff read and history write must share a transaction with each other. */
    private suspend fun Database.visibleHistory(rows: List<HistoryUpdate>): List<HistoryUpdate> {
        val context = currentCoroutineContext()
        val accepted = ArrayList<HistoryUpdate>(rows.size)
        for (batch in rows.chunked(400)) {
            context.ensureActive()
            val cutoffs = historyQueries.getHistoryResetAtByChapterIds(batch.map { it.chapterId })
                .executeAsList().associate { it.chapter_id to requireNotNull(it.reset_at_millis) }
            batch.filterTo(accepted) { it.readAt.time > cutoffs.getValue(it.chapterId) }
        }
        return accepted
    }

    override suspend fun copyReadTimestamps(historyUpdates: List<HistoryUpdate>): List<HistoryUpdate> {
        if (historyUpdates.isEmpty()) return emptyList()
        return handler.await(true) {
            val context = currentCoroutineContext()
            val accepted = visibleHistory(historyUpdates)
            accepted.forEach { update ->
                context.ensureActive()
                historyQueries.copyReadTimestamp(update.chapterId, update.readAt)
            }
            context.ensureActive()
            accepted
        }
    }
    // KMK <--

    override suspend fun recordReadingSession(session: HistoryUpdate) {
        if (session.chapterId <= 0L || session.readAt.time <= 0L || session.sessionReadDuration <= 0L) return
        val id = requireNotNull(session.sessionId) { "Actual session requires a stable identity" }
        require(id.isNotBlank() && session.sessionReadDuration <= session.readAt.time) { "Invalid reading session" }
        handler.await(inTransaction = true) {
            val existing = historyQueries.getReadingSessionById(id).executeAsOneOrNull()
            if (existing != null) {
                check(
                    existing.chapter_id == session.chapterId &&
                        existing.ended_at_millis == session.readAt.time &&
                        existing.duration_millis == session.sessionReadDuration,
                ) { "Conflicting reading session identity" }
                return@await
            }
            // KMK --> A delayed reader callback may arrive after its session was cleared.
            if (visibleHistory(listOf(session)).isEmpty()) return@await
            // KMK <--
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.ERROR) { "History database operation failed" }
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.ERROR) { "History database operation failed" }
        }
    }
    // SY <--
}
