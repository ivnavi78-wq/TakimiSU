package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select

// KMK -->
/** A complete manual scan can check two independent pairs in the same network window. */
internal fun <T> List<T>.radarSourceBatches(
    manual: Boolean,
    canStopAfterPair: Boolean,
    host: (T) -> String?,
): List<List<T>> {
    if (!manual || canStopAfterPair) return chunked(2)
    return chunked(4).flatMap { group ->
        // Unknown or repeated hosts retain the original request schedule.
        if (group.size > 2 && group.mapNotNull(host).distinct().size == group.size) {
            listOf(group)
        } else {
            group.chunked(2)
        }
    }
}

/** Refill a free slot immediately. Only the parent coroutine mutates the ranking or emits previews. */
internal suspend fun <S, T> List<S>.collectRadarResults(
    parallelism: Int,
    query: suspend (S) -> T,
    keepGoing: () -> Boolean = { true },
    consume: suspend (S, T) -> Unit,
) = coroutineScope {
    require(parallelism > 0)
    val pending = mutableListOf<Deferred<Pair<S, T>>>()
    val remaining = this@collectRadarResults.iterator()
    while (pending.isNotEmpty() || remaining.hasNext()) {
        currentCoroutineContext().ensureActive()
        while (pending.size < parallelism && remaining.hasNext()) {
            val source = remaining.next()
            pending.add(async { source to query(source) })
        }
        val index = select<Int> {
            pending.forEachIndexed { index, task -> task.onAwait { index } }
        }
        val (source, value) = pending.removeAt(index).await()
        consume(source, value)
        if (!keepGoing()) {
            pending.forEach { it.cancel() }
            break
        }
    }
}
// KMK <--
