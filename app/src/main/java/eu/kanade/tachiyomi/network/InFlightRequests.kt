package eu.kanade.tachiyomi.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Shares only overlapping requests. No completed-result cache. */
internal class InFlightRequests<K, V>(private val scope: CoroutineScope) {
    private class Entry<V>(val task: Deferred<V>, var waiters: Int = 0)
    private val lock = Any()
    private val entries = mutableMapOf<K, Entry<V>>()

    suspend fun await(key: K, fetch: suspend () -> V): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            val (entry, joined) = synchronized(lock) {
                val existing = entries[key]
                if (existing != null && existing.task.isCancelled && !existing.task.isCompleted) {
                    // A cancelled fetch may still be releasing resources. Do not overlap a retry.
                    existing to false
                } else {
                    val selected = existing?.takeUnless { it.task.isCompleted }
                        ?: Entry(scope.async(start = CoroutineStart.LAZY) { fetch() }).also { created ->
                            entries[key] = created
                            created.task.invokeOnCompletion {
                                synchronized(lock) {
                                    if (entries[key] === created) entries.remove(key)
                                }
                            }
                        }
                    selected.waiters++
                    selected to true
                }
            }
            if (!joined) {
                // Waiting for the old request is itself cancellable.
                entry.task.join()
                continue
            }
            try {
                return entry.task.await()
            } finally {
                synchronized(lock) {
                    entry.waiters--
                    if (entry.waiters == 0 && !entry.task.isCompleted) {
                        entry.task.cancel()
                    }
                }
            }
        }
    }
}
