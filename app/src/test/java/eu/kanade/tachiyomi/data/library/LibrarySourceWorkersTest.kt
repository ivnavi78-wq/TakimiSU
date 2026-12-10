package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
class LibrarySourceWorkersTest {
    @Test
    fun `direct title and merged donor share base slots without blocking other sources`() = runBlocking {
        val slots = LibrarySourceSlots { 1 }
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val direct = async {
            slots.withSlot(4) {
                entered.complete(Unit)
                finish.await()
            }
        }
        entered.await()
        val donor = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { slots.withSlot(4) { true } }
        assertFalse(donor.isCompleted)
        slots.withSlot(5) { assertFalse(donor.isCompleted) }
        direct.cancelAndJoin()
        assertTrue(withTimeout(2_000L) { donor.await() })
    }

    @Test
    fun `adaptive worker waits until tail and health conditions hold then drains unique queue entries`() = runBlocking {
        withTimeout(5_000) {
            val remaining = MutableStateFlow(3)
            val healthy = MutableStateFlow(0)
            val baseStarted = CompletableDeferred<Unit>()
            val extraStarted = CompletableDeferred<Unit>()
            val releaseBase = CompletableDeferred<Unit>()
            val entered = AtomicInteger()
            val next = AtomicInteger()
            val processed = mutableListOf<Int>()
            val run = async {
                runLibrarySourceWorkers(
                    primaryCount = 2,
                    allowTailWorker = true,
                    remainingSources = remaining,
                    healthyStreak = healthy,
                    tailEligible = {
                        TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, false)
                    },
                    hasRemainingWork = { next.get() < 20 },
                ) { extra ->
                    if (extra) {
                        extraStarted.complete(Unit)
                    } else {
                        if (entered.incrementAndGet() == 2) baseStarted.complete(Unit)
                        releaseBase.await()
                    }
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= 20) break
                        processed.add(index)
                    }
                }
            }
            baseStarted.await()
            healthy.value = 8
            assertFalse(extraStarted.isCompleted)
            remaining.value = 2
            extraStarted.await()
            releaseBase.complete(Unit)
            run.await()
            assertEquals((0 until 20).toList(), processed.sorted())
        }
    }

    @Test
    fun `ineligible tail does not delay completed source and fixed modes never add workers`() = runBlocking {
        withTimeout(5_000) {
            for (adaptive in listOf(false, true)) {
                val remaining = MutableStateFlow(if (adaptive) 3 else 1)
                val healthy = MutableStateFlow(8)
                val entered = AtomicInteger()
                runLibrarySourceWorkers(
                    primaryCount = 2,
                    allowTailWorker = adaptive,
                    remainingSources = remaining,
                    healthyStreak = healthy,
                    tailEligible = {
                        TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, false)
                    },
                    hasRemainingWork = { true },
                ) { extra ->
                    assertFalse(extra)
                    entered.incrementAndGet()
                }
                assertEquals(2, entered.get())
            }
        }
    }

    @Test
    fun `tail resumes after recovery without bypassing backoff or claiming entries twice`() = runBlocking {
        withTimeout(5_000) {
            val remaining = MutableStateFlow(1)
            val healthy = MutableStateFlow(8)
            val backoff = AtomicBoolean(false)
            val releasePrimary = CompletableDeferred<Unit>()
            val firstPassFinished = CompletableDeferred<Unit>()
            val checkedBackoff = CompletableDeferred<Unit>()
            val resumed = CompletableDeferred<Unit>()
            val tailPasses = AtomicInteger()
            val next = AtomicInteger()
            val processed = mutableListOf<Int>()
            val run = async {
                runLibrarySourceWorkers(
                    primaryCount = 2,
                    allowTailWorker = true,
                    remainingSources = remaining,
                    healthyStreak = healthy,
                    tailEligible = {
                        if (backoff.get() && healthy.value >= 8) checkedBackoff.complete(Unit)
                        TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, backoff.get())
                    },
                    hasRemainingWork = { next.get() < 4 },
                ) { extra ->
                    if (!extra) {
                        releasePrimary.await()
                    } else if (tailPasses.incrementAndGet() == 1) {
                        processed.add(next.getAndIncrement())
                        backoff.set(true)
                        healthy.value = 0
                        firstPassFinished.complete(Unit)
                    } else {
                        while (next.get() < 4) processed.add(next.getAndIncrement())
                        resumed.complete(Unit)
                    }
                }
            }
            firstPassFinished.await()
            healthy.value = 8
            checkedBackoff.await()
            assertEquals(1, tailPasses.get())
            backoff.set(false)
            healthy.value = 9
            resumed.await()
            releasePrimary.complete(Unit)
            run.await()
            assertEquals(2, tailPasses.get())
            assertEquals((0 until 4).toList(), processed.sorted())
        }
    }

    @Test
    fun `waiting for tail recovery ends with primary completion or cancellation`() = runBlocking {
        withTimeout(5_000) {
            for (cancel in listOf(false, true)) {
                val remaining = MutableStateFlow(1)
                val healthy = MutableStateFlow(8)
                val releasePrimary = CompletableDeferred<Unit>()
                val tailPaused = CompletableDeferred<Unit>()
                val activePrimary = AtomicInteger()
                val tailPasses = AtomicInteger()
                val run = async {
                    runLibrarySourceWorkers(
                        primaryCount = 2,
                        allowTailWorker = true,
                        remainingSources = remaining,
                        healthyStreak = healthy,
                        tailEligible = {
                            TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, false)
                        },
                        hasRemainingWork = { true },
                    ) { extra ->
                        if (extra) {
                            tailPasses.incrementAndGet()
                            healthy.value = 0
                            tailPaused.complete(Unit)
                        } else {
                            activePrimary.incrementAndGet()
                            try {
                                releasePrimary.await()
                            } finally {
                                activePrimary.decrementAndGet()
                            }
                        }
                    }
                }
                tailPaused.await()
                if (cancel) {
                    run.cancelAndJoin()
                } else {
                    releasePrimary.complete(Unit)
                    run.await()
                }
                assertEquals(0, activePrimary.get())
                assertEquals(1, tailPasses.get())
            }
        }
    }

    @Test
    fun `cancelled source records every active phase before its final partial snapshot`() = runBlocking {
        withTimeout(5_000) {
            var now = 0L
            val phases = LibrarySourcePhaseTimings { now }
            val allStarted = CompletableDeferred<Unit>()
            val active = AtomicInteger()
            var result: LibraryUpdateSummary.SourceTiming? = null
            var snapshots = 0
            val run = async {
                var completed = false
                try {
                    runLibrarySourceWorkers(
                        primaryCount = 2,
                        allowTailWorker = true,
                        remainingSources = MutableStateFlow(1),
                        healthyStreak = MutableStateFlow(8),
                        tailEligible = { true },
                        hasRemainingWork = { true },
                    ) {
                        phases.measurePhase(LibrarySourcePhaseTimings.Phase.TITLE_REFRESH) {
                            if (active.incrementAndGet() == 3) allStarted.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                active.decrementAndGet()
                            }
                        }
                    }
                    completed = true
                } finally {
                    snapshots++
                    result = LibraryUpdateSummary.SourceTiming(
                        queued = 12,
                        waitMillis = 0,
                        elapsedMillis = now,
                        throttledTitles = 0,
                        effectiveConcurrency = 3,
                        phases = phases.snapshot(),
                        completed = completed,
                    )
                }
            }
            allStarted.await()
            now = 40L
            run.cancelAndJoin()
            assertTrue(run.isCancelled)
            assertEquals(0, active.get())
            assertEquals(1, snapshots)
            assertEquals(false, result?.completed)
            assertEquals(40L, result?.elapsedMillis)
            assertEquals(LibraryUpdateSummary.PhaseTiming(3L, 120L), result?.phases?.get("title_refresh"))
        }
    }

    @Test
    fun `fixed source counts remain fixed and backoff blocks adaptive worker`() {
        assertEquals(2, TakimiUpdateAccelerator.baseSourceConcurrency(0))
        for (count in 1..4) assertEquals(count, TakimiUpdateAccelerator.baseSourceConcurrency(count))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(1, 7, false))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(3, 20, false))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(1, 20, true))
        assertTrue(TakimiUpdateAccelerator.canAddTailWorker(1, 8, false))
    }
}
// KMK <--
