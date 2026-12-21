package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.LocalHistoryResetPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

// KMK -->
class LocalHistoryResetPolicyTest {
    private val oldSession = BackupReadingSession("old", 100L, 5L)
    private val old = BackupHistory("/chapter", 100L, 200L, listOf(oldSession))

    @Test
    fun `absent reset preserves the original even for legacy timestamps`() {
        val legacy = old.copy(lastRead = 0L)
        assertSame(legacy, LocalHistoryResetPolicy.afterReset(legacy, 0L))
        assertSame(old, LocalHistoryResetPolicy.afterReset(old, 0L))
    }

    @Test
    fun `older and equal events cannot reappear after local clear`() {
        assertNull(LocalHistoryResetPolicy.afterReset(old, 100L))
        assertNull(LocalHistoryResetPolicy.afterReset(old, 101L))
        assertNull(LocalHistoryResetPolicy.afterReset(old.copy(lastRead = 0L), 100L))
    }

    @Test
    fun `only fresh sessions survive locally and the other device keeps its copy`() {
        val newer = BackupReadingSession("new", 150L, 10L)
        val cloud = old.copy(lastRead = 150L, readDuration = 210L, readingSessions = listOf(oldSession, newer))
        val local = LocalHistoryResetPolicy.afterReset(cloud, 100L)
        assertEquals(BackupHistory("/chapter", 150L, 0L, listOf(newer)), local)
        assertEquals(local, LocalHistoryResetPolicy.afterReset(cloud.copy(lastRead = 0L), 100L))
        assertEquals(listOf(oldSession, newer), cloud.readingSessions)
        assertEquals(210L, cloud.readDuration)
    }

    @Test
    fun `a later legacy timestamp cannot prove old cumulative time is fresh`() {
        assertEquals(BackupHistory("/chapter", 120L), LocalHistoryResetPolicy.afterReset(old.copy(lastRead = 120L), 100L))
    }
}
// KMK <--
