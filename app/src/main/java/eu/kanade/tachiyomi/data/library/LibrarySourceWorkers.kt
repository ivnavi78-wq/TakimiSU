package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

// KMK -->
/** Ordinary and merged library entries share the same base capacity for a real source. */
internal class LibrarySourceSlots(private val capacity: (Long) -> Int) {
    private val slots = ConcurrentHashMap<Long, Semaphore>()

    suspend fun <T> withSlot(source: Long, adaptiveTail: Boolean = false, block: suspend () -> T): T {
        // The scheduler grants at most one additional worker for a healthy source.
        if (adaptiveTail) return block()
        return slots.computeIfAbsent(source) { Semaphore(capacity(it)) }.withPermit { block() }
    }
}

/** The optional tail worker can recover, but must not keep an exhausted source alive waiting. */
internal suspend fun runLibrarySourceWorkers(
    primaryCount: Int,
    allowTailWorker: Boolean,
    remainingSources: StateFlow<Int>,
    healthyStreak: StateFlow<Int>,
    tailEligible: () -> Boolean,
    hasRemainingWork: () -> Boolean,
    consumeQueue: suspend (extra: Boolean) -> Unit,
) = coroutineScope {
    val primaryDone = MutableStateFlow(false)
    val primary = List(primaryCount) {
        async { consumeQueue(false) }
    }
    val tail = if (allowTailWorker) {
        async {
            while (!primaryDone.value && hasRemainingWork()) {
                combine(remainingSources, healthyStreak, primaryDone) { _, _, done ->
                    done || tailEligible()
                }.first { it }
                if (primaryDone.value || !hasRemainingWork()) break
                // A temporary backoff stops new claims, not the worker for the entire run.
                if (tailEligible()) consumeQueue(true)
            }
        }
    } else {
        null
    }
    primary.awaitAll()
    primaryDone.value = true
    tail?.await()
    Unit
}
// KMK <--
