package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.service.SourceManager

// KMK -->
@OptIn(ExperimentalCoroutinesApi::class)
class SourcePreferenceStartupTest {
    private val ready = MutableStateFlow(false)
    private val manager = mockk<SourceManager> {
        every { isInitialized } returns ready
        every { getAll() } returns emptyList()
    }
    private val creator = PreferenceBackupCreator(manager, mockk())

    @Test
    fun delayedInitializationAndReadyEmptyProfilesAreDistinct() = runTest {
        val pending = async(start = CoroutineStart.UNDISPATCHED) { creator.createSource(false) }
        assertFalse(pending.isCompleted)
        verify(exactly = 0) { manager.getAll() }
        ready.value = true
        assertTrue(pending.await().isEmpty())
        assertTrue(creator.createSource(true).isEmpty())
        assertEquals(0L, testScheduler.currentTime)
        verify(exactly = 2) { manager.getAll() }
    }

    @Test
    fun disabledSectionDoesNotConsultTheManager() = runTest {
        assertTrue(creator.createSource(includePrivatePreferences = true, enabled = false).isEmpty())
        assertEquals(0L, testScheduler.currentTime)
        verify(exactly = 0) { manager.isInitialized }
        verify(exactly = 0) { manager.getAll() }
    }

    @Test
    fun stalledInitializationFailsTheExportWithoutReadingAnEmptySnapshot() = runTest {
        val result = runCatching { creator.createSource(false) }
        assertEquals(IllegalStateException::class.java, result.exceptionOrNull()?.javaClass)
        assertEquals(15_000L, testScheduler.currentTime)
        verify(exactly = 0) { manager.getAll() }
    }

    @Test
    fun cancellingTheBackupStopsWaitingImmediately() = runTest {
        val pending = async(start = CoroutineStart.UNDISPATCHED) { creator.createSource(true) }
        pending.cancelAndJoin()
        ready.value = true
        assertTrue(pending.isCancelled)
        assertEquals(0L, testScheduler.currentTime)
        verify(exactly = 0) { manager.getAll() }
    }
}
// KMK <--
