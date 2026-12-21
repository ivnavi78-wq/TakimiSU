package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

// KMK -->
internal object ChapterRequestPolicy {
    enum class Retry { STOP, REPEAT, REFRESH_URL }

    /** Never start another automatic attempt after spending a full default socket timeout on this page. */
    fun imageRetry(signal: SourceFailureSignal, elapsedMs: Long, canRefreshUrl: Boolean): Retry = when {
        elapsedMs >= 30_000L || signal.deferred || signal.authentication || signal.challenge || signal.rateLimited -> Retry.STOP
        canRefreshUrl && (signal.httpCode == 404 || signal.httpCode == 410) -> Retry.REFRESH_URL
        signal.stopImmediateRetry -> Retry.STOP
        else -> Retry.REPEAT
    }

    /** The key is exported in opt-in diagnostics. Keep titles, addresses and exception text out. */
    fun reason(error: Throwable): String = when (error) {
        is CancellationException -> "cancelled"
        is Exception -> SourceFailureSignal.remoteReason(error)
        else -> "unclassified"
    }

    /** Local cooldowns do not count as requests. A second server refusal ends this attempt. */
    suspend fun <T> downloadRequest(sourceId: Long, block: suspend () -> T): T {
        val priority = SourceRequestPriority.BACKGROUND
        var retriedRateLimit = false
        while (true) {
            try {
                val result = SourceRateLimiter.withPermitOrDefer(sourceId, priority) {
                    LibraryCallCancellation.duringFetch(block = block)
                }
                SourceRateLimiter.onRequestSuccess(sourceId)
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: SourceRateLimiter.SourceCooldownException) {
                // A challenge requires the user's intervention. Do not park each image for fifteen minutes.
                if (e.reason == "challenge_cooldown") throw e
                delay(e.remainingMillis.coerceAtLeast(250L))
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val signal = SourceFailureSignal.from(e)
                SourceRateLimiter.onRequestFailure(sourceId, signal, priority)
                if (!signal.rateLimited || signal.deferred || retriedRateLimit) throw e
                // Re-enter the limiter to observe the server's cooldown before trying again.
                retriedRateLimit = true
            }
        }
    }
}
// KMK <--
