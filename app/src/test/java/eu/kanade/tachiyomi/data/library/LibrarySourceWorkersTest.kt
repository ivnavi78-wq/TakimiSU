package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class LibrarySourceWorkersTest {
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
                runLibrarySourceWorkers(2, true, remaining, healthy, {
                    TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, false)
                }) { extra ->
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
                runLibrarySourceWorkers(2, adaptive, remaining, healthy, {
                    TakimiUpdateAccelerator.canAddTailWorker(remaining.value, healthy.value, false)
                }) { extra ->
                    assertFalse(extra)
                    entered.incrementAndGet()
                }
                assertEquals(2, entered.get())
            }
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
