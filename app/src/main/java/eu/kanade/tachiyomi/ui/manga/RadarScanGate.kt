package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.network.KeyedMutex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

// KMK -->
/** A tap must not queue behind a batch waiting for the entire library update. Only interrupt
 * read-only lookups of this title, never the caller's batch or an ongoing migration. */
internal class RadarScanGate {
    private class Superseded : CancellationException("Replaced by a foreground search")

    private val locks = KeyedMutex<Long>()
    private val background = mutableMapOf<Long, MutableSet<Job>>()

    suspend fun <T> withLock(id: Long, foreground: Boolean, superseded: T, block: suspend () -> T): T {
        if (foreground) {
            currentCoroutineContext().ensureActive()
            val pending = synchronized(background) { background.remove(id).orEmpty() }
            pending.forEach { it.cancel(Superseded()) }
            return locks.withLock(id, block)
        }
        return try {
            coroutineScope {
                val lookup = coroutineContext.job
                synchronized(background) { background.getOrPut(id) { mutableSetOf() }.add(lookup) }
                try {
                    locks.withLock(id, block)
                } finally {
                    synchronized(background) {
                        val pending = background[id]
                        if (pending != null && pending.remove(lookup) && pending.isEmpty()) background.remove(id)
                    }
                }
            }
        } catch (_: Superseded) {
            currentCoroutineContext().ensureActive()
            superseded
        }
    }
}
// KMK <--
