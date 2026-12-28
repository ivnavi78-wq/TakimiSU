package eu.kanade.tachiyomi.data.backup.restore

// KMK -->
/**
 * Compensations live only for the portable section. Never replace a newer snapshot, including
 * when rolling back two successive changes in the same store. The stores publish immutable values.
 */
internal class PortableRestoreBatch {
    private val undo = ArrayDeque<() -> Boolean>()

    fun onRollback(action: () -> Boolean) {
        undo.addFirst(action)
    }

    fun <S, T> change(
        lock: Any,
        read: () -> S,
        restore: (S) -> Boolean,
        write: () -> T,
    ): T = synchronized(lock) {
        val before = read()
        try {
            write()
        } finally {
            val applied = read()
            if (applied != before) {
                onRollback {
                    synchronized(lock) {
                        val current = read()
                        current == before || (current == applied && restore(before))
                    }
                }
            }
        }
    }

    fun finish() = undo.clear()

    fun rollback(): Boolean {
        var complete = true
        while (undo.isNotEmpty()) {
            val restore = undo.removeFirst()
            try {
                if (!restore()) complete = false
            } catch (_: Exception) {
                // Try the remaining stores even if this one is no longer writable.
                complete = false
            }
        }
        return complete
    }
}
// KMK <--
