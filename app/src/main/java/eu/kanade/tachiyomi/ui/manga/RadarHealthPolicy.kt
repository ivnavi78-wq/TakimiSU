package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.network.SourceFailureSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** Local Radar health evidence, separate from HTTP/server cooldown enforcement. */
internal object RadarHealthPolicy {
    const val FAILURE_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun shouldRecord(error: Throwable?, httpCode: Int? = null): Boolean {
        val causes = generateSequence(error) { cause ->
            cause.cause?.takeUnless { it === cause }
        }.take(8).toList()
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
        return causes.none {
            when (RadarErrorPolicy.classify(it.message.orEmpty())) {
                RadarErrorPolicy.Kind.URL_CHANGED,
                RadarErrorPolicy.Kind.ACCESS_RESTRICTED,
                RadarErrorPolicy.Kind.EMPTY_CHAPTERS,
                RadarErrorPolicy.Kind.MISSING_SOURCE,
                -> true
                else -> false
            }
        }
    }

    fun isRecent(last: Long, now: Long): Boolean =
        last >= 0L && now >= last && now - last < FAILURE_WINDOW_MS
}

internal data class RadarFailureStreak(val count: Int, val lastElapsed: Long) {
    fun next(now: Long): RadarFailureStreak {
        val previous = if (RadarHealthPolicy.isRecent(lastElapsed, now)) count.coerceIn(0, 999) else 0
        return RadarFailureStreak(previous + 1, now)
    }
}
