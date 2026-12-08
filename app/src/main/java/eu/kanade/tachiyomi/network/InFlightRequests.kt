package eu.kanade.tachiyomi.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Shares only overlapping requests. No completed-result cache. */
internal class InFlightRequests<K, V>(private val scope: CoroutineScope) {
    private class Entry<V>(val task: Deferred<V>, var waiters: Int = 0)
    private val lock = Any()
    private val entries = mutableMapOf<K, Entry<V>>()

    suspend fun await(key: K, fetch: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        val entry = synchronized(lock) {
            val existing = entries[key]?.takeUnless { it.task.isCompleted || it.task.isCancelled }
            val selected = existing ?: Entry(scope.async(start = CoroutineStart.LAZY) { fetch() })
                .also { entries[key] = it }
            selected.waiters++
            selected
        }
        try {
            return entry.task.await()
        } finally {
            val lastWaiter = synchronized(lock) {
                entry.waiters--
                if (entry.waiters == 0) {
                    if (entries[key] === entry) entries.remove(key)
                    entry.task.cancel()
                    true
                } else false
            }
            if (lastWaiter) withContext(NonCancellable) { entry.task.join() }
        }
    }
}
