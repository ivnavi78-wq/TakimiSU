package eu.kanade.tachiyomi.data.library

// KMK -->
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LibraryUpdatePowerTest {
    private val awake = LibraryPowerCounter.State(interactive = true, idle = false, powerSave = false)
    private val off = awake.copy(interactive = false)

    @Test
    fun `same source rates exclude queue waits and count each outcome once across sleep and cancellation`() {
        var now = 0L
        var slept = 0L
        val live = LibraryUpdateLiveProgress(uptimeMillis = { 100 + now - slept }) { now }
        live.begin(mapOf(1L to 2, 2L to 4), automatic = true)
        val counter = LibraryPowerCounter(awake)
        live.startSource(1)
        live.recordSuccess(1)
        now = 30_000L
        counter.record(live.snapshot()!!, off)
        live.recordDeferred(1, "offline")
        live.finishSource(1)
        now = 40_000L
        live.startSource(2)
        live.recordFailure(2, timedOut = true)
        now = 45_000L
        counter.record(live.snapshot()!!, off.copy(idle = true, powerSave = true))
        now = 65_000L
        slept = 20_000L
        assertEquals(65_000L, live.snapshot()?.elapsedMillis)
        assertEquals(20_000L, live.snapshot()?.deepSleepMillis)
        counter.record(live.snapshot()!!, off)
        now = 70_000L
        live.recordSuccess(2)
        counter.record(live.snapshot()!!, awake)
        now = 100_000L
        live.recordSkipped(2)
        counter.record(live.snapshot()!!)
        live.finish(LibraryUpdateLiveProgress.Completion.CANCELLED)
        val report = counter.report()
        assertEquals(report.deepSleepMillis, live.lastResult()?.snapshot?.deepSleepMillis)
        assertEquals(20_000L, report.deepSleepMillis)
        assertEquals(20_000L, report.idleModeMillis)
        assertEquals(20_000L, report.powerSaveMillis)
        assertEquals(2, report.transitions)
        assertEquals(LibraryPowerWindow(60_000, 1, 0, 0, 0, 1), report.windows.interactive)
        assertEquals(LibraryPowerWindow(40_000, 1, 1, 1, 1, 0), report.windows.nonInteractive)
        assertEquals(30_000L, counter.source(1)!!.interactive.elapsedMillis)
        assertEquals(0L, counter.source(1)!!.nonInteractive.elapsedMillis)
        assertNull(counter.source(1)!!.nonInteractive.successesPerMinute)
        assertEquals(2.0, counter.source(2)!!.nonInteractive.successesPerMinute)
        assertEquals(30_000L, counter.source(2)!!.interactive.elapsedMillis)
        assertNull(counter.source(3))
    }

    @Test
    fun `already asleep and multiple transitions retain idle intervals with no completions`() {
        var now = 0L
        val live = LibraryUpdateLiveProgress(uptimeMillis = { now + if (now > 0) 1L else 0L }) { now }
        live.begin(mapOf(1L to 10), automatic = false)
        live.startSource(1)
        val counter = LibraryPowerCounter(off)
        now = 50_000L
        counter.record(live.snapshot()!!, awake)
        repeat(7) { live.recordSuccess(1) }
        now = 70_000L
        counter.record(live.snapshot()!!, off)
        now = 110_000L
        counter.record(live.snapshot()!!, awake)
        repeat(3) { live.recordSuccess(1) }
        live.finishSource(1)
        counter.record(live.snapshot()!!)
        val report = counter.report()
        assertEquals(0L, report.deepSleepMillis)
        assertEquals(3, report.transitions)
        assertEquals(0.0, report.windows.nonInteractive.successesPerMinute)
        assertEquals(90_000L, report.windows.nonInteractive.elapsedMillis)
        assertEquals(10, report.windows.interactive.successful)
        assertEquals(60_000L, live.tailSnapshot()?.durationMillis)
    }
}
// KMK <--
