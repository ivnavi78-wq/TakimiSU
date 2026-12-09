package eu.kanade.tachiyomi.ui.reader.loader

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.PriorityQueue

/**
 * One pending entry per key. Each caller owns its own demand, so cancelling
 * a preload cannot remove another caller's visible-page request.
 */
internal class PageRequestQueue<K, V>(private val keyOf: (V) -> K) {
    internal class Ticket<K>(val key: K)
    internal data class Work<K, V>(val key: K, val value: V, val priority: Int, val forceRefresh: Boolean)
    private data class Demand(val priority: Int, val forceRefresh: Boolean)

    private class Entry<K, V>(val key: K, val value: V, val sequence: Long) {
        val demands = mutableMapOf<Ticket<K>, Demand>()
        var priority = 0
    }

    private val lock = Any()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pending = mutableMapOf<K, Entry<K, V>>()
    private val active = mutableSetOf<K>()
    private val ordered = PriorityQueue<Entry<K, V>>(
        compareByDescending<Entry<K, V>> { it.priority }.thenBy { it.sequence },
    )
    private var sequence = 0L
    private var closed = false

    /** prepare runs only for accepted work; it must be short and must not perform I/O. */
    fun offer(value: V, priority: Int, forceRefresh: Boolean = false, prepare: (() -> Boolean)? = null): Ticket<K>? = synchronized(lock) {
        val key = keyOf(value)
        if (closed || key in active) return@synchronized null
        if (prepare != null && !prepare()) return@synchronized null
        val existing = pending[key]
        val entry = existing ?: Entry(key, value, sequence++).also { pending[key] = it }
        val ticket = Ticket(key)
        entry.demands[ticket] = Demand(priority, forceRefresh)
        if (existing == null) {
            entry.priority = priority
            ordered.add(entry)
        } else if (priority > entry.priority) {
            ordered.remove(entry)
            entry.priority = priority
            ordered.add(entry)
        }
        signal.trySend(Unit)
        ticket
    }

    fun cancel(ticket: Ticket<K>): Unit = synchronized(lock) {
        val entry = pending[ticket.key] ?: return@synchronized
        if (entry.demands.remove(ticket) == null) return@synchronized
        if (entry.demands.isEmpty()) {
            ordered.remove(entry)
            pending.remove(ticket.key)
        } else {
            val priority = entry.demands.values.maxOf { it.priority }
            if (priority != entry.priority) {
                ordered.remove(entry)
                entry.priority = priority
                ordered.add(entry)
            }
        }
    }

    suspend fun take(): Work<K, V>? {
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val work = synchronized(lock) {
                    val entry = ordered.poll() ?: return@synchronized null
                    pending.remove(entry.key)
                    active.add(entry.key)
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

    fun finish(key: K) {
        synchronized(lock) { active.remove(key) }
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
