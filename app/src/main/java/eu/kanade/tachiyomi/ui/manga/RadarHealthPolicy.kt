package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.network.SourceFailureSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** Local Radar health evidence, separate from HTTP/server cooldown enforcement. */
internal object RadarHealthPolicy {
    const val FAILURE_WINDOW_MS = 24L * 60L * 60L * 1000L
    const val STREAK_WINDOW_MS = 120_000L
    const val TRANSPORT_PAUSE_MS = 120_000L
    const val RATE_LIMIT_PAUSE_MS = 60_000L
    const val CHALLENGE_PAUSE_MS = 15 * 60_000L

    fun shouldRecord(error: Throwable?, httpCode: Int? = null): Boolean {
        val causes = generateSequence(error) { cause ->
            cause.cause?.takeUnless { it === cause }
        }.take(8).toList()
        // KMK --> A local limit across multiple pages is not an outage of the catalogue.
        if (causes.any { it is eu.kanade.tachiyomi.data.library.LibraryFetchDeadline }) return false
        // KMK <--
        if (causes.any { it is CancellationException && it !is TimeoutCancellationException }) return false
        if (causes.any {
                val message = it.message.orEmpty()
                message.contains("cooldown", ignoreCase = true) || message.contains("cooling down", ignoreCase = true)
            }
        ) {
            return false
        }
        val signal = error?.let(SourceFailureSignal::from)
        if (signal?.deferred == true) return false
        if (signal?.rateLimited == true || signal?.challenge == true) return true
        if (httpCode in setOf(401, 403, 404, 410, 451)) return false
        if (signal?.authentication == true && !signal.rateLimited && !signal.challenge) return false
        if (signal?.httpCode in setOf(401, 403, 404, 410, 451) && signal?.rateLimited != true && signal?.challenge != true) {
            return false
        }
        if (causes.any {
                when (RadarErrorPolicy.classify(it.message.orEmpty())) {
                    RadarErrorPolicy.Kind.URL_CHANGED,
                    RadarErrorPolicy.Kind.ACCESS_RESTRICTED,
                    RadarErrorPolicy.Kind.EMPTY_CHAPTERS,
                    RadarErrorPolicy.Kind.MISSING_SOURCE,
                    RadarErrorPolicy.Kind.AUTH_REQUIRED,
                    // KMK -->
                    RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT,
                    // KMK <--
                    -> true
                    else -> false
                }
            }
        ) {
            return false
        }
        return httpCode == 429 || httpCode?.let { it in 500..599 } == true ||
            causes.any { TakimiUpdateAccelerator.isCircuitBreakerTrippableError(it, it.message) }
    }

    fun isRecent(last: Long, now: Long): Boolean =
        last >= 0L && now >= last && now - last < FAILURE_WINDOW_MS

    fun isRecentFailure(last: Long, now: Long): Boolean =
        last >= 0L && now >= last && now - last < STREAK_WINDOW_MS

    fun pauseMillis(rateLimited: Boolean, challenge: Boolean, count: Int): Long = when {
        rateLimited -> RATE_LIMIT_PAUSE_MS
        challenge -> CHALLENGE_PAUSE_MS
        count >= 3 -> TRANSPORT_PAUSE_MS
        else -> 0L
    }

    // Persisted Radar deadlines are local heuristics, never the HTTP Retry-After
    // deadline (the shared network limiter enforces that separately).
    fun boundedDeadline(lastUpdated: Long, deadline: Long, reason: String): Long {
        val limit = when {
            reason.startsWith("HTTP 429") -> RATE_LIMIT_PAUSE_MS
            reason.startsWith("HTTP 403") || reason.startsWith("Cloudflare") -> CHALLENGE_PAUSE_MS
            else -> TRANSPORT_PAUSE_MS
        }
        return deadline.coerceAtMost(lastUpdated.coerceIn(0L, Long.MAX_VALUE - limit) + limit)
    }
}

internal data class RadarFailureStreak(val count: Int, val lastElapsed: Long) {
    fun next(now: Long): RadarFailureStreak {
        val previous = if (RadarHealthPolicy.isRecentFailure(lastElapsed, now)) count.coerceIn(0, 999) else 0
        return RadarFailureStreak(previous + 1, now)
    }
}
