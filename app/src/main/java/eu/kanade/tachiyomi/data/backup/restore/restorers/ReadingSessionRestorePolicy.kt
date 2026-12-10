package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession

/** Session IDs are globally unique in SQLite, not just within one manga. */
internal object ReadingSessionRestorePolicy {
    private data class Owner(
        val source: Long,
        val mangaUrl: String,
        val chapterUrl: String,
        val chapterIdentity: BackupHistoryChapterIdentity?,
        val session: BackupReadingSession,
    )

    fun validateSession(session: BackupReadingSession) {
        require(
            session.id.isNotBlank() && session.endedAtMillis > 0L &&
                session.durationMillis in 1L..session.endedAtMillis,
        ) { "Invalid reading session" }
    }

    /** Identical repeats are idempotent; conflicting owners or payloads are not. */
    fun validateSnapshot(manga: List<BackupManga>) = validateSnapshot(manga) {}

    fun validateSnapshot(manga: List<BackupManga>, checkCancelled: () -> Unit) {
        SnapshotValidator().validate(manga, checkCancelled)
    }

    /** Keep one ownership index across batches, without retaining the manga object graph. */
    class SnapshotValidator {
        private val owners = mutableMapOf<String, Owner>()

        fun validate(manga: List<BackupManga>, checkCancelled: () -> Unit) {
            for (entry in manga) {
                checkCancelled()
                for (history in entry.history) {
                    checkCancelled()
                    for (session in history.readingSessions) {
                        checkCancelled()
                        validateSession(session)
                        val owner = Owner(entry.source, entry.url, history.url, history.chapterIdentity, session)
                        val previous = owners.putIfAbsent(session.id, owner)
                        check(previous == null || previous == owner) { "Conflicting reading session identity" }
                    }
                }
            }
            checkCancelled()
        }
    }
}
