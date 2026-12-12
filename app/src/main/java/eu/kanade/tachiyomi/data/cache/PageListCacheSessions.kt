package eu.kanade.tachiyomi.data.cache

/**
 * A delayed cache save belongs to the newest loader for a chapter.
 * Stripes bound the number of locks without serializing unrelated disk writes.
 */
internal class PageListCacheSessions<K : Any> {
    class Session<K : Any> internal constructor(internal val key: K)

    private class Stripe<K : Any> {
        val sessions = mutableMapOf<K, Session<K>>()
    }

    private val stripes = List(32) { Stripe<K>() }

    private fun stripe(key: K): Stripe<K> = stripes[(key.hashCode() and Int.MAX_VALUE) % stripes.size]

    fun begin(key: K): Session<K> {
        val stripe = stripe(key)
        return synchronized(stripe) {
            Session(key).also { stripe.sessions[key] = it }
        }
    }

    // KMK -->
    fun invalidateAll() {
        for (stripe in stripes) {
            synchronized(stripe) { stripe.sessions.clear() }
        }
    }
    // KMK <--

    /** Retire even if writing fails. An older loader can never become current again. */
    fun finish(session: Session<K>, write: () -> Unit = {}): Boolean {
        val stripe = stripe(session.key)
        return synchronized(stripe) {
            if (stripe.sessions[session.key] !== session) return@synchronized false
            try {
                write()
                true
            } finally {
                if (stripe.sessions[session.key] === session) stripe.sessions.remove(session.key)
            }
        }
    }
}
