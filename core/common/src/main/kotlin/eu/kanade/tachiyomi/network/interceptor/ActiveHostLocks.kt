package eu.kanade.tachiyomi.network.interceptor

import java.util.concurrent.locks.ReentrantReadWriteLock

// KMK -->
/** A lease starts before waiting for the host lock. The last caller drops both the lock
 * and the attempt counter. A nested call or an interrupted waiter cannot split the group. */
internal class ActiveHostLocks {
    internal class State {
        val lock = ReentrantReadWriteLock()
        var attempts = 0
        var users = 0
    }

    private val hosts = HashMap<String, State>()

    internal val size: Int get() = synchronized(hosts) { hosts.size }

    fun <T> withHost(host: String, action: (State) -> T): T {
        val state = synchronized(hosts) { hosts.getOrPut(host) { State() }.also { it.users++ } }
        try {
            return action(state)
        } finally {
            synchronized(hosts) {
                if (--state.users == 0) hosts.remove(host)
            }
        }
    }
}
// KMK <--
