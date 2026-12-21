package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncWorkPolicyTest {
    @Test
    fun `automatic immediate work is distinct from periodic and retains automatic priority`() {
        val automatic = SyncWorkPolicy.immediate(manual = false)
        val manual = SyncWorkPolicy.immediate(manual = true)
        assertNotEquals(SyncWorkPolicy.TAG_AUTO, automatic.name)
        assertNotEquals(manual.name, automatic.name)
        assertEquals(setOf(SyncWorkPolicy.TAG_JOB, SyncWorkPolicy.TAG_AUTO, SyncWorkPolicy.TAG_AUTO_NOW), automatic.tags)
        assertEquals(setOf(SyncWorkPolicy.TAG_JOB, SyncWorkPolicy.TAG_MANUAL), manual.tags)
    }

    @Test
    fun `only chained local snapshot failure may unblock chapter refresh`() {
        for (stage in SyncStage.entries) {
            assertEquals(stage == SyncStage.LOCAL_SNAPSHOT, SyncWorkPolicy.canContinueLibraryUpdate(true, stage))
            assertFalse(SyncWorkPolicy.canContinueLibraryUpdate(false, stage))
        }
    }

    // KMK -->
    @Test
    fun `stop callback cannot cancel an immediate restart captured by a delayed query`() {
        for (manual in listOf(true, false)) {
            assertFalse(SyncWorkPolicy.cancelRunningById(false, SyncWorkPolicy.immediate(manual).tags))
        }
        assertTrue(SyncWorkPolicy.cancelRunningById(true, setOf(SyncWorkPolicy.TAG_JOB, SyncWorkPolicy.TAG_AUTO)))
        val chained = setOf(SyncWorkPolicy.TAG_JOB, SyncWorkPolicy.TAG_MANUAL, SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE)
        assertTrue(SyncWorkPolicy.cancelRunningById(false, chained))
    }
    // KMK <--

    @Test
    fun `delayed enqueue rejects stopped changed disabled and already running requests`() {
        assertTrue(SyncWorkPolicy.canEnqueue(1, 1, 2, 2, enabled = true, running = false))
        assertFalse(SyncWorkPolicy.canEnqueue(1, 2, 2, 2, enabled = true, running = false))
        assertFalse(SyncWorkPolicy.canEnqueue(1, 1, 2, 3, enabled = true, running = false))
        assertFalse(SyncWorkPolicy.canEnqueue(1, 1, 2, 2, enabled = false, running = false))
        assertFalse(SyncWorkPolicy.canEnqueue(1, 1, 2, 2, enabled = true, running = true))
    }
}
