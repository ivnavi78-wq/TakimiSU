package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibrarySourcePhaseTimingsTest {
    @Test
    fun `overlapping phases record worker sums rather than elapsed source time`() {
        var now = 0L
        val timings = LibrarySourcePhaseTimings { now }
        val phase = LibrarySourcePhaseTimings.Phase.REMOTE_FETCH
        val first = timings.start()
        now = 10L
        val second = timings.start()
        now = 40L
        timings.finish(phase, first)
        now = 60L
        timings.finish(phase, second)
        assertEquals(
            mapOf("remote_fetch" to LibraryUpdateSummary.PhaseTiming(2L, 90L)),
            timings.snapshot(),
        )
    }

    @Test
    fun `failed phases are counted and cancellation propagates`() = runBlocking {
        var now = 0L
        val timings = LibrarySourcePhaseTimings { now }
        val cancellation = CancellationException("fixture")
        val error = runCatching {
            timings.measurePhase(LibrarySourcePhaseTimings.Phase.LOCAL_APPLY) {
                now = 20L
                throw cancellation
            }
        }.exceptionOrNull()
        assertTrue(error === cancellation)
        assertEquals(
            LibraryUpdateSummary.PhaseTiming(1L, 20L),
            timings.snapshot()["local_apply"],
        )
        val disabled: LibrarySourcePhaseTimings? = null
        assertEquals(42, disabled.measurePhase(LibrarySourcePhaseTimings.Phase.REMOTE_FETCH) { 42 })
    }
}
