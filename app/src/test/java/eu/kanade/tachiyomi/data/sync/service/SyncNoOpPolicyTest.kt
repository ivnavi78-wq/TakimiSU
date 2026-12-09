package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncNoOpPolicyTest {
    private val session = BackupReadingSession("fixture", 100L, 20L)
    private val history = BackupHistory("/chapter", 100L, 30L, listOf(session))

    @Test
    fun `identical or older history requires no apply if sessions are already present`() {
        assertTrue(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history.copy())))
        assertTrue(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history.copy(lastRead = 90, readDuration = 20))))
        assertTrue(SyncNoOpPolicy.historyAlreadyApplied(null, emptyList()))
    }

    @Test
    fun `missing new or changed sessions and progress require apply`() {
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(null, listOf(history)))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history.copy(lastRead = 101))))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history.copy(readDuration = 31))))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history.copy(readingSessions = listOf(session.copy(durationMillis = 21))))))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history.copy(readingSessions = emptyList())), listOf(history)))
    }

    @Test
    fun `ambiguous or inconsistent history never bypasses restore`() {
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history, history), listOf(history)))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history.copy(readDuration = 10)), listOf(history.copy(readDuration = 10))))
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history.copy(lastRead = 0)), listOf(history.copy(lastRead = 0))))
        val overflow = history.copy(
            readDuration = Long.MAX_VALUE,
            readingSessions = listOf(
                session.copy(durationMillis = Long.MAX_VALUE),
                session.copy(id = "other", durationMillis = 1),
            ),
        )
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(overflow), listOf(overflow)))
    }

    @Test
    fun `duplicate incoming chapter history cannot bypass restore`() {
        assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(history), listOf(history, history.copy())))
    }

    @Test
    fun `track no-op uses actual local precision and preserves binding`() {
        val backup = BackupTracking(syncId = 1, libraryId = 7, mediaId = 42, lastChapterRead = 5F)
        val local = backup.getTrackImpl().copy(id = 1, mangaId = 1, libraryId = 99)
        assertTrue(SyncNoOpPolicy.tracksAlreadyApplied(listOf(local), listOf(backup)))
        assertTrue(SyncNoOpPolicy.tracksAlreadyApplied(listOf(local.copy(lastChapterRead = 6.0)), listOf(backup)))
        assertFalse(SyncNoOpPolicy.tracksAlreadyApplied(listOf(local.copy(lastChapterRead = 4.9999999)), listOf(backup)))
        assertFalse(SyncNoOpPolicy.tracksAlreadyApplied(emptyList(), listOf(backup)))
        assertThrows(IllegalStateException::class.java) {
            SyncNoOpPolicy.tracksAlreadyApplied(listOf(local), listOf(backup.copy(mediaId = 43)))
        }
    }
}
