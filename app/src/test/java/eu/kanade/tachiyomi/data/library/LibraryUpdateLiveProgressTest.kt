package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryUpdateLiveProgressTest {
    @Test
    fun `queued active deferred and finished sources are distinct`() {
        var now = 100L
        val tracker = LibraryUpdateLiveProgress { now }
        tracker.begin(mapOf(1L to 2, 2L to 1), automatic = false)
        assertTrue(tracker.running.value)
        assertEquals(LibraryUpdateLiveProgress.SourcePhase.WAITING, tracker.snapshot()!!.sources[1].phase)

        tracker.startSource(1L)
        tracker.startTitle(1L)
        tracker.recordDeferred(1L)
        tracker.endTitle(1L, processed = true)
        tracker.startTitle(1L)
        now = 600L
        val active = tracker.snapshot()!!
        assertEquals(3, active.total)
        assertEquals(1, active.processed)
        assertEquals(1, active.active)
        assertEquals(1, active.deferred)
        assertEquals(500L, active.sources.first().elapsedMillis)

        tracker.endTitle(1L, processed = true)
        tracker.finishSource(1L)
        now = 900L
        assertEquals(500L, tracker.snapshot()!!.sources.first().elapsedMillis)
        assertEquals(LibraryUpdateLiveProgress.SourcePhase.FINISHED, tracker.snapshot()!!.sources.first().phase)
    }

    @Test
    fun `cancelled title is not counted as processed and next run has no stale state`() {
        val tracker = LibraryUpdateLiveProgress { 10L }
        tracker.begin(mapOf(1L to 1), automatic = true)
        tracker.startSource(1L)
        tracker.startTitle(1L)
        tracker.endTitle(1L, processed = false)
        assertEquals(0, tracker.snapshot()!!.processed)
        assertEquals(0, tracker.snapshot()!!.active)
        tracker.clear()
        assertFalse(tracker.running.value)
        assertNull(tracker.snapshot())

        tracker.begin(emptyMap(), automatic = false)
        tracker.finishChapterPhase()
        assertEquals(LibraryUpdateLiveProgress.Phase.FINALIZING, tracker.snapshot()!!.phase)
        assertEquals(0, tracker.snapshot()!!.total)
        assertFalse(tracker.snapshot()!!.automatic)
    }
}
