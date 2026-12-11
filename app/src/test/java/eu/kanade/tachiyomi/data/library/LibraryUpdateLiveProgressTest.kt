package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryUpdateLiveProgressTest {
    // KMK -->
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `final result is observable when an empty run finishes between collector dispatches`() = runTest {
        val tracker = LibraryUpdateLiveProgress { 100L }
        var observed: LibraryUpdateLiveProgress.ResultSnapshot? = null
        backgroundScope.launch { tracker.result.collect { observed = it } }
        runCurrent()
        tracker.begin(emptyMap(), automatic = false)
        tracker.finish(LibraryUpdateLiveProgress.Completion.COMPLETED)
        runCurrent()
        assertFalse(tracker.running.value)
        assertEquals(LibraryUpdateLiveProgress.Completion.COMPLETED, observed?.completion)
        assertEquals(0, observed?.snapshot?.total)
    }

    @Test
    fun `cancellation after a terminal outcome does not put that title back in remaining work`() {
        val tracker = LibraryUpdateLiveProgress { 100L }
        tracker.begin(mapOf(1L to 2), automatic = false)
        tracker.startSource(1L)
        tracker.startTitle(1L)
        tracker.recordSuccess(1L)
        // A cancellation can arrive while reporting this result, before title cleanup returns.
        assertEquals(1, tracker.snapshot()!!.processed)
        tracker.endTitle(1L)
        tracker.finish(LibraryUpdateLiveProgress.Completion.CANCELLED)
        val snapshot = tracker.lastResult()!!.snapshot
        assertEquals(1, snapshot.successful)
        assertEquals(1, snapshot.processed)
        assertEquals(1, snapshot.total - snapshot.processed)
        assertEquals(0, snapshot.active)
    }

    @Test
    fun `completed result includes final unpolled title and freezes its time`() {
        var now = 100L
        val tracker = LibraryUpdateLiveProgress { now }
        tracker.begin(mapOf(1L to 2), automatic = false)
        tracker.startSource(1L)
        repeat(2) {
            tracker.startTitle(1L)
            tracker.recordSuccess(1L)
            tracker.endTitle(1L)
        }
        now = 600L
        tracker.finishSource(1L)
        tracker.finishChapterPhase()
        tracker.finish(LibraryUpdateLiveProgress.Completion.COMPLETED)
        now = 10_000L

        assertFalse(tracker.running.value)
        assertNull(tracker.snapshot())
        val result = tracker.lastResult()!!
        assertEquals(LibraryUpdateLiveProgress.Completion.COMPLETED, result.completion)
        assertEquals(2, result.snapshot.processed)
        assertEquals(2, result.snapshot.successful)
        assertEquals(500L, result.snapshot.elapsedMillis)
        assertEquals(500L, result.snapshot.sources.single().elapsedMillis)
    }

    @Test
    fun `cancelled result keeps remaining work and is replaced by next run`() {
        val tracker = LibraryUpdateLiveProgress { 100L }
        tracker.begin(mapOf(1L to 2), automatic = false)
        tracker.startSource(1L)
        tracker.startTitle(1L)
        tracker.endTitle(1L)
        tracker.finish(LibraryUpdateLiveProgress.Completion.CANCELLED)
        val result = tracker.lastResult()!!
        assertEquals(LibraryUpdateLiveProgress.Completion.CANCELLED, result.completion)
        assertEquals(2, result.snapshot.total - result.snapshot.processed)
        assertEquals(0, result.snapshot.active)

        tracker.begin(mapOf(2L to 1), automatic = true)
        assertNull(tracker.lastResult())
        assertEquals(1, tracker.snapshot()!!.total)
        tracker.finish(LibraryUpdateLiveProgress.Completion.FAILED)
        assertEquals(LibraryUpdateLiveProgress.Completion.FAILED, tracker.lastResult()!!.completion)
        tracker.clear()
        assertNull(tracker.lastResult())
    }
    // KMK <--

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
        tracker.endTitle(1L)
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
        tracker.endTitle(1L)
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
            queue = mapOf(1L to 3),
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
        assertEquals(3, snapshot.total)
        assertEquals(3, snapshot.processed)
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
        tracker.endTitle(1L)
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

    // KMK -->
    @Test
    fun `tail counts terminal outcomes across concurrent sources and excludes finalization`() {
        var clock = 40L
        val tracker = LibraryUpdateLiveProgress { clock }
        tracker.begin(mapOf(1L to 7, 2L to 3), automatic = false)
        repeat(4) { tracker.recordSuccess(1) }
        tracker.recordFailure(1)
        tracker.recordSkipped(2)
        assertNull(tracker.tailSnapshot())
        clock = 140L
        tracker.recordDeferred(2, "offline")
        assertEquals(LibraryUpdateSummary.Tail(100L, 3, 2, 2), tracker.tailSnapshot())
        repeat(2) { tracker.recordSuccess(1) }
        clock = 390L
        tracker.recordSuccess(2)
        tracker.finishChapterPhase()
        clock += 1_000L
        assertEquals(LibraryUpdateSummary.Tail(100L, 3, 2, 2, 250L), tracker.tailSnapshot())
        tracker.finish(LibraryUpdateLiveProgress.Completion.COMPLETED)
        tracker.begin(mapOf(1L to 11), automatic = true)
        repeat(7) { tracker.recordSuccess(1) }
        assertNull(tracker.tailSnapshot())
        tracker.recordSuccess(1)
        assertEquals(LibraryUpdateSummary.Tail(0L, 3, 1, 3), tracker.tailSnapshot())
        tracker.finish(LibraryUpdateLiveProgress.Completion.CANCELLED)
        assertNull(tracker.tailSnapshot())
    }

    @Test
    fun `nearest ranks are bounded independently of lifetime counts`() {
        assertNull(LibraryUpdateSummary.Latency.from(emptyList()))
        assertEquals(LibraryUpdateSummary.Latency(100, 50, 95, 99), LibraryUpdateSummary.Latency.from((100L downTo 1).toList()))
        val phases = LibrarySourcePhaseTimings { 5_000L }
        repeat(5_000) { phases.finish(LibrarySourcePhaseTimings.Phase.REMOTE_FETCH, it.toLong()) }
        assertEquals(4096, phases.remoteLatency()?.samples)
        assertEquals(5000L, phases.snapshot()["remote_fetch"]?.count)
    }
    // KMK <--
}
