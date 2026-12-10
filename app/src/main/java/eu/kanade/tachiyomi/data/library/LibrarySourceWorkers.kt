package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/** The optional tail worker must not keep a completed source alive waiting for eligibility. */
internal suspend fun runLibrarySourceWorkers(
    primaryCount: Int,
    allowTailWorker: Boolean,
    remainingSources: StateFlow<Int>,
    healthyStreak: StateFlow<Int>,
    tailEligible: () -> Boolean,
    consumeQueue: suspend (extra: Boolean) -> Unit,
) = coroutineScope {
    val primaryDone = MutableStateFlow(false)
    val primary = List(primaryCount) {
        async { consumeQueue(false) }
    }
    val tail = if (allowTailWorker) {
        async {
            combine(remainingSources, healthyStreak, primaryDone) { _, _, done ->
                done || tailEligible()
            }.first { it }
            if (!primaryDone.value && tailEligible()) consumeQueue(true)
        }
    } else {
        null
    }
    primary.awaitAll()
    primaryDone.value = true
    tail?.await()
    Unit
}
