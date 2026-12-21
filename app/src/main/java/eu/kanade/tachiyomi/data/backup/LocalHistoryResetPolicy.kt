package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.Database

// KMK -->
/** Only the receiving device applies its own clear time. Never mutate the shared snapshot. */
internal object LocalHistoryResetPolicy {
    fun afterReset(history: BackupHistory, resetAt: Long): BackupHistory? {
        if (resetAt <= 0L) return history
        val sessions = history.readingSessions.filter { it.endedAtMillis > resetAt }
        val readAt = maxOf(history.lastRead, sessions.maxOfOrNull { it.endedAtMillis } ?: 0L)
        if (readAt <= resetAt) return null
        // The aggregate can contain years of cleared history. Only identified new sessions
        // can add time to the locally retained total, once per session ID.
        return history.copy(lastRead = readAt, readDuration = 0L, readingSessions = sessions)
    }
}

/** Resolve against local chapter IDs only after the caller established release ownership. */
internal suspend fun Database.historyResetTimes(chapterIds: Collection<Long>): Map<Long, Long> = buildMap {
    for (ids in chapterIds.chunked(400)) {
        currentCoroutineContext().ensureActive()
        for (row in historyQueries.getHistoryResetAtByChapterIds(ids).executeAsList()) {
            val resetAt = requireNotNull(row.reset_at_millis)
            if (resetAt > 0L) put(row.chapter_id, resetAt)
        }
    }
}
// KMK <--
