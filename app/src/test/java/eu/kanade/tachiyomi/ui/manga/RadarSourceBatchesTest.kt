package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

// KMK -->
class RadarSourceBatchesTest {
    @Test
    fun `a full manual scan checks up to four different hosts and retains the source order`() {
        for (count in 1..30) {
            val sources = (1..count).toList()
            val batches = sources.radarSourceBatches(manual = true, canStopAfterPair = false) { "host-$it" }
            check(batches == sources.chunked(4))
            check(batches.flatten() == sources)
        }
    }

    @Test
    fun `background and early stop scans never expand their request budget`() {
        val sources = (1..12).toList()
        check(sources.radarSourceBatches(manual = false, canStopAfterPair = false) { error("host queried") } == sources.chunked(2))
        check(sources.radarSourceBatches(manual = true, canStopAfterPair = true) { error("host queried") } == sources.chunked(2))
    }

    @Test
    fun `shared and unknown hosts keep the original pairs`() {
        val batches = (1..12).toList().radarSourceBatches(manual = true, canStopAfterPair = false) {
            when (it) {
                2, 3 -> "shared"
                8 -> null
                else -> "host-$it"
            }
        }
        check(batches.map { it.size } == listOf(2, 2, 2, 2, 4))
        check(batches.flatten() == (1..12).toList())
    }

    @Test
    fun `slow first host never holds back the fifth or hides a verified preview`() = runTest {
        val slow = CompletableDeferred<Unit>()
        val fifth = CompletableDeferred<Unit>()
        val seen = mutableListOf<Int>()
        val scan = async {
            (1..5).toList().collectRadarResults(4, { id ->
                if (id == 1) slow.await()
                id
            }) { id, result ->
                check(id == result)
                seen.add(result)
                if (id == 5) fifth.complete(Unit)
            }
        }
        fifth.await()
        check(1 !in seen && 5 in seen && !scan.isCompleted)
        slow.complete(Unit)
        scan.await()
        check(seen.last() == 1 && seen.sorted() == (1..5).toList())
    }

    @Test
    fun `cancellation cleans up both workers without launching queued requests`() = runTest {
        val entered = mutableListOf<Int>()
        val exited = mutableListOf<Int>()
        val ready = CompletableDeferred<Unit>()
        val scan = async {
            (1..5).toList().collectRadarResults<Int, Unit>(2, { id ->
                entered.add(id)
                if (entered.size == 2) ready.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    exited.add(id)
                }
            }) { _, _ -> error("cancelled") }
        }
        ready.await()
        scan.cancelAndJoin()
        check(entered == listOf(1, 2) && exited.sorted() == entered)
    }

    @Test
    fun `discarding a stale snapshot cancels the pending worker and does not start the next source`() = runTest {
        var valid = true
        val started = mutableListOf<Int>()
        var cleaned = false
        (1..5).toList().collectRadarResults(
            parallelism = 2,
            query = { id ->
                started.add(id)
                if (id == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        cleaned = true
                    }
                }
                id
            },
            keepGoing = { valid },
        ) { _, _ -> valid = false }
        check(cleaned && started == listOf(1, 2))
    }
}
// KMK <--
