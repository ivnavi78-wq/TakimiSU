package eu.kanade.tachiyomi.ui.reader.loader

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.PriorityQueue

// KMK -->
/**
 * One pending entry per key. Each caller owns its own demand, so cancelling
 * a preload cannot remove another caller's visible-page request.
 */
internal class PageRequestQueue<K, V>(
    private val workers: Int = Int.MAX_VALUE,
    private val keyOf: (V) -> K,
) {
    internal class Ticket<K>(val key: K)
    internal data class Work<K, V>(val key: K, val value: V, val priority: Int, val forceRefresh: Boolean)
    private data class Demand(val priority: Int, val forceRefresh: Boolean)

    private class Entry<K, V>(val key: K, val value: V, val sequence: Long) {
        val demands = mutableMapOf<Ticket<K>, Demand>()
        var priority = 0
        var owner: Job? = null
        var stopping = false
        var preempted = false
    }

    private val lock = Any()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pending = mutableMapOf<K, Entry<K, V>>()
    private val active = mutableMapOf<K, Entry<K, V>>()
    private val ordered = PriorityQueue<Entry<K, V>>(
        compareByDescending<Entry<K, V>> { it.priority }.thenBy { it.sequence },
    )
    private var sequence = 0L
    private var closed = false

    /** prepare runs only for accepted work; it must be short and must not perform I/O. */
    fun offer(
        value: V,
        priority: Int,
        forceRefresh: Boolean = false,
        joinActive: Boolean = false,
        prepare: (() -> Boolean)? = null,
    ): Ticket<K>? {
        val key = keyOf(value)
        val ticket = Ticket(key)
        val interrupt = synchronized(lock) {
            if (closed) return null
            val running = active[key]
            if (running != null) {
                // A second holder can join an active transfer, but never reset its status or force a retry.
                if (!joinActive || forceRefresh) return null
                running.demands[ticket] = Demand(priority, false)
                running.priority = maxOf(running.priority, priority)
                return ticket
            }
            if (prepare != null && !prepare()) return null
            val existing = pending[key]
            val entry = existing ?: Entry(key, value, sequence++).also { pending[key] = it }
            entry.demands[ticket] = Demand(priority, forceRefresh)
            if (existing == null || priority > entry.priority) {
                if (existing != null) ordered.remove(entry)
                entry.priority = priority
                ordered.add(entry)
            }
            signal.trySend(Unit)
            if (priority > 0) preemptPreload() else null
        }
        // Cancelling a call may synchronously invoke extension code.
        interrupt?.cancel()
        return ticket
    }

    /** Called with lock held. Resume the interrupted preload once, with its original FIFO position. */
    private fun preemptPreload(): Job? {
        if (active.size < workers || active.values.any { it.stopping }) return null
        val victim = active.values.filter { it.priority == 0 && !it.preempted && it.owner != null }
            .maxByOrNull { it.sequence } ?: return null
        victim.preempted = true
        victim.stopping = true
        return victim.owner
    }

    fun bind(key: K, owner: Job) {
        val interrupt = synchronized(lock) {
            val entry = active[key]
            if (closed || entry == null || entry.stopping) return@synchronized owner
            entry.owner = owner
            if ((ordered.peek()?.priority ?: 0) > 0) preemptPreload() else null
        }
        interrupt?.cancel()
    }

    fun cancel(ticket: Ticket<K>) {
        val interrupt = synchronized(lock) {
            val running = active[ticket.key]
            val entry = running ?: pending[ticket.key] ?: return
            if (entry.demands.remove(ticket) == null) return
            entry.priority = entry.demands.values.maxOfOrNull { it.priority } ?: 0
            if (running == null) {
                ordered.remove(entry)
                if (entry.demands.isEmpty()) pending.remove(ticket.key) else ordered.add(entry)
                return
            }
            if (entry.demands.isEmpty()) {
                entry.stopping = true
                entry.owner
            } else if ((ordered.peek()?.priority ?: 0) > 0) {
                preemptPreload()
            } else {
                null
            }
        }
        interrupt?.cancel()
    }

    suspend fun take(): Work<K, V>? {
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val work = synchronized(lock) {
                    val entry = ordered.poll() ?: return@synchronized null
                    pending.remove(entry.key)
                    active[entry.key] = entry
                    Work(entry.key, entry.value, entry.priority, entry.demands.values.any { it.forceRefresh })
                }
                if (work != null) return work
                if (signal.receiveCatching().isClosed) return null
            }
        } finally {
            // A consumer can be cancelled just after consuming the wake-up. Pass the
            // notification on if any work is still pending, even on cancellation.
            synchronized(lock) {
                if (ordered.isNotEmpty()) signal.trySend(Unit)
            }
        }
    }

    fun isActive(key: K): Boolean = synchronized(lock) { key in active }

    /** Publish only after releasing the key, so a collector seeing Error can immediately retry. */
    fun finish(key: K, interrupted: Boolean = false, publish: () -> Unit = {}) {
        synchronized(lock) {
            val entry = active.remove(key) ?: return
            if (!closed && interrupted && entry.stopping && entry.demands.isNotEmpty()) {
                entry.stopping = false
                entry.owner = null
                pending[key] = entry
                ordered.add(entry)
                signal.trySend(Unit)
            }
            publish()
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            pending.clear()
            ordered.clear()
            signal.close()
        }
    }
}
// KMK <--
