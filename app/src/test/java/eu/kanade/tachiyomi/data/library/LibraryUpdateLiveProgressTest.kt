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
        tracker.recordDeferred(1L, "rate_limit_cooldown")
        tracker.endTitle(1L, processed = true)
        tracker.startTitle(1L)
        now = 600L
        val active = tracker.snapshot()!!
        assertEquals(3, active.total)
        assertEquals(1, active.processed)
        assertEquals(1, active.active)
        assertEquals(1, active.deferred)
        assertEquals(mapOf("rate_limit_cooldown" to 1), active.sources.first().deferredReasons)
        assertEquals(500L, active.sources.first().elapsedMillis)

        tracker.recordSuccess(1L)
        tracker.endTitle(1L, processed = true)
        tracker.finishSource(1L)
        now = 900L
        assertEquals(500L, tracker.snapshot()!!.sources.first().elapsedMillis)
        assertEquals(LibraryUpdateLiveProgress.SourcePhase.FINISHED, tracker.snapshot()!!.sources.first().phase)
        assertEquals(1, tracker.snapshot()!!.successful)
    }

    @Test
    fun `queue wait stops when source starts while processing time continues`() {
        var now = 100L
        val tracker = LibraryUpdateLiveProgress { now }
        tracker.begin(mapOf(1L to 1), automatic = false)
        now = 600L
        assertEquals(500L, tracker.snapshot()!!.sources.single().queueWaitMillis)
        assertEquals(0L, tracker.snapshot()!!.sources.single().elapsedMillis)

        tracker.startSource(1L)
        now = 900L
        assertEquals(500L, tracker.snapshot()!!.sources.single().queueWaitMillis)
        assertEquals(300L, tracker.snapshot()!!.sources.single().elapsedMillis)

        tracker.finishSource(1L)
        now = 1200L
        assertEquals(500L, tracker.snapshot()!!.sources.single().queueWaitMillis)
        assertEquals(300L, tracker.snapshot()!!.sources.single().elapsedMillis)
    }

    @Test
    fun `scope counts and aggregate reasons do not leak raw values`() {
        val tracker = LibraryUpdateLiveProgress { 10L }
        tracker.begin(
            queue = mapOf(1L to 2),
            automatic = false,
            librarySize = 20,
            selectedScopeSize = 10,
            selectionScope = "category",
        )
        tracker.recordDeferred(1L, "unrecognized private message")
        tracker.recordFailure(1L)
        tracker.recordSkipped(1L)
        val snapshot = tracker.snapshot()!!
        assertEquals(20, snapshot.librarySize)
        assertEquals(10, snapshot.selectedScopeSize)
        assertEquals(2, snapshot.total)
        assertEquals(1, snapshot.failed)
        assertEquals(1, snapshot.skipped)
        assertEquals(mapOf("other" to 1), snapshot.sources.single().deferredReasons)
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
