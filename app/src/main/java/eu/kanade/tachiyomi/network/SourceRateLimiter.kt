package eu.kanade.tachiyomi.network

import android.os.SystemClock
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
enum class SourceRequestPriority(val baseDelayMs: Long, val yieldsToReader: Boolean = false) {
    READER(0L),
    USER_ACTION(200L),
    BACKGROUND(650L, yieldsToReader = true),
    LIBRARY_TAIL(USER_ACTION.baseDelayMs, yieldsToReader = true),
    ;

    internal fun baseDelayWithBackoff(penaltyMs: Long): Long =
        if (this == LIBRARY_TAIL && penaltyMs > 0L) BACKGROUND.baseDelayMs else baseDelayMs

    companion object {
        internal fun forLibraryUpdate(
            automatic: Boolean,
            remainingSources: Int,
            throttled: Boolean,
            largeQueueReady: Boolean = false,
            throttledPeer: Boolean = false,
        ): SourceRequestPriority = when {
            throttled -> BACKGROUND
            automatic && largeQueueReady && (remainingSources == 1 || (remainingSources == 2 && throttledPeer)) -> LIBRARY_TAIL
            !automatic && (remainingSources == 1 || largeQueueReady) -> LIBRARY_TAIL
            else -> BACKGROUND
        }
    }
}
// KMK <--

object SourceRateLimiter {
    private const val MAX_INTERVAL_MS = 6_000L
    private const val READER_CAP_MS = 450L
    private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
    private const val ACCESS_DENIED_COOLDOWN_MS = 15 * 60_000L
    private const val MIN_READER_INTERVAL_MS = 100L
    private const val BACKGROUND_PRIORITY_WAIT_MS = 5_000L

    private class Bucket {
        val stateLock = Any()
        var nextAllowedElapsedMs: Long = 0L
        var cooldownUntilElapsedMs: Long = 0L
        var cooldownReason: String = "source_cooldown"

        @Volatile
        var dynamicPenaltyMs: Long = 0L
        var successStreak: Int = 0
        val activeReaderRequests = AtomicInteger(0)
    }

    private val buckets = ConcurrentHashMap<Long, Bucket>()

    private fun bucketFor(sourceId: Long): Bucket = buckets.computeIfAbsent(sourceId) { Bucket() }

    class SourceCooldownException(
        val sourceId: Long,
        val remainingMillis: Long,
        val reason: String = "source_cooldown",
        // KMK --> A CDN deadline belongs to this exception, not to every request of this source.
        val hostDeadlineMillis: Long? = null,
        // KMK <--
    ) : Exception("Source is cooling down")

    fun activeCooldownReason(sourceId: Long): String? {
        val bucket = buckets[sourceId] ?: return null
        return synchronized(bucket.stateLock) {
            bucket.cooldownReason.takeIf { bucket.cooldownUntilElapsedMs > SystemClock.elapsedRealtime() }
        }
    }

    private fun Bucket.extendCooldown(until: Long, reason: String) {
        if (until > cooldownUntilElapsedMs) {
            cooldownUntilElapsedMs = until
            cooldownReason = reason
        }
    }

    internal fun hasActiveBackoff(sourceId: Long): Boolean {
        val bucket = buckets[sourceId] ?: return false
        return synchronized(bucket.stateLock) {
            bucket.dynamicPenaltyMs > 0L || bucket.cooldownUntilElapsedMs > SystemClock.elapsedRealtime()
        }
    }

    fun remainingCooldownMillis(sourceId: Long): Long {
        val bucket = buckets[sourceId] ?: return 0L
        return synchronized(bucket.stateLock) {
            (bucket.cooldownUntilElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }
    }

    suspend fun <T> withPermit(
        sourceId: Long,
        priority: SourceRequestPriority,
        block: suspend () -> T,
    ): T = acquire(sourceId, priority, false, block)

    suspend fun <T> withPermitOrDefer(
        sourceId: Long,
        priority: SourceRequestPriority,
        block: suspend () -> T,
    ): T = acquire(sourceId, priority, true, block)

    private suspend fun <T> acquire(
        sourceId: Long,
        priority: SourceRequestPriority,
        deferOnCooldown: Boolean,
        block: suspend () -> T,
    ): T {
        val bucket = bucketFor(sourceId)
        if (priority == SourceRequestPriority.READER) {
            bucket.activeReaderRequests.incrementAndGet()
        }
        try {
            val queuedAt = SystemClock.elapsedRealtime()

            // Grant only when the request can actually start. Cancelled waiters do
            // not reserve slots, and a new penalty is observed by waiting requests.
            while (true) {
                currentCoroutineContext().ensureActive()
                val waitMs = synchronized(bucket.stateLock) {
                    val now = SystemClock.elapsedRealtime()
                    val cooldownWait = (bucket.cooldownUntilElapsedMs - now).coerceAtLeast(0L)
                    if (cooldownWait > 0L) {
                        if (deferOnCooldown) throw SourceCooldownException(sourceId, cooldownWait, bucket.cooldownReason)
                        cooldownWait
                    } else if (priority.yieldsToReader && bucket.activeReaderRequests.get() > 0 &&
                        now - queuedAt < BACKGROUND_PRIORITY_WAIT_MS
                    ) {
                        450L
                    } else {
                        val remaining = (bucket.nextAllowedElapsedMs - now).coerceAtLeast(0L)
                        if (remaining > 0L) {
                            remaining
                        } else {
                            val step = when (priority) {
                                SourceRequestPriority.READER -> (bucket.dynamicPenaltyMs / 4L)
                                    .coerceIn(MIN_READER_INTERVAL_MS, READER_CAP_MS)
                                else -> (priority.baseDelayWithBackoff(bucket.dynamicPenaltyMs) + bucket.dynamicPenaltyMs)
                                    .coerceAtMost(MAX_INTERVAL_MS)
                            }
                            bucket.nextAllowedElapsedMs = now + step
                            0L
                        }
                    }
                }
                if (waitMs == 0L) break
                delay(waitMs.coerceAtMost(1_000L))
            }

            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hostCooldown = generateSequence<Throwable>(e) { cause ->
                    cause.cause?.takeUnless { it === cause }
                }.take(8).filterIsInstance<HostCooldownException>().firstOrNull()
                if (hostCooldown != null) {
                    // HostCooldownInterceptor already blocks the affected host before network I/O.
                    // An image CDN or secondary host is not proof that the whole extension is blocked.
                    currentCoroutineContext().ensureActive()
                    throw SourceCooldownException(
                        sourceId,
                        (hostCooldown.untilElapsedMillis - SystemClock.elapsedRealtime()).coerceAtLeast(0L),
                        "host_cooldown",
                        hostDeadlineMillis = hostCooldown.untilElapsedMillis,
                    )
                }
                throw e
            }
        } finally {
            if (priority == SourceRequestPriority.READER) {
                bucket.activeReaderRequests.decrementAndGet()
            }
        }
    }

    internal fun onRequestFailure(
        sourceId: Long,
        signal: SourceFailureSignal,
        @Suppress("UNUSED_PARAMETER") priority: SourceRequestPriority = SourceRequestPriority.BACKGROUND,
    ) {
        // A title may require login while other titles remain public. Do not pause
        // an entire source based on individual authorization failures.
        val code = signal.protectionCode ?: return
        onResponseCode(sourceId, code, sourceWideAccessDenied = signal.sourceWideAccessDenied)
    }

    fun onResponseCode(
        sourceId: Long,
        httpCode: Int,
        retryAfterMillis: Long? = null,
        sourceWideAccessDenied: Boolean = false,
    ) {
        val bucket = bucketFor(sourceId)
        synchronized(bucket.stateLock) {
            when (httpCode) {
                429 -> {
                    bucket.successStreak = 0
                    bucket.dynamicPenaltyMs = if (bucket.dynamicPenaltyMs == 0L) {
                        900L
                    } else {
                        (bucket.dynamicPenaltyMs * 2L).coerceAtMost(MAX_INTERVAL_MS)
                    }
                    bucket.extendCooldown(
                        SystemClock.elapsedRealtime() + maxOf(RATE_LIMIT_COOLDOWN_MS, retryAfterMillis?.coerceIn(0L, Long.MAX_VALUE / 2) ?: 0L),
                        "rate_limit_cooldown",
                    )
                }
                401, 403 -> {
                    if (sourceWideAccessDenied) {
                        bucket.successStreak = 0
                        bucket.extendCooldown(
                            SystemClock.elapsedRealtime() + ACCESS_DENIED_COOLDOWN_MS,
                            "challenge_cooldown",
                        )
                    }
                }
                503, 502, 504 -> {
                    bucket.successStreak = 0
                    bucket.dynamicPenaltyMs = (bucket.dynamicPenaltyMs + 500L).coerceAtMost(MAX_INTERVAL_MS)
                    if (retryAfterMillis != null && retryAfterMillis > 0) {
                        bucket.extendCooldown(
                            SystemClock.elapsedRealtime() + retryAfterMillis.coerceAtMost(Long.MAX_VALUE / 2),
                            "server_retry_after",
                        )
                    }
                }
                in 200..299 -> bucket.recordSuccess(SystemClock.elapsedRealtime())
            }
        }
    }

    /**
     * A successful extension fetch may not expose its HTTP response code.
     * Recover the temporary spacing penalty, never clear an active server cooldown.
     */
    internal fun onRequestSuccess(sourceId: Long) {
        val bucket = buckets[sourceId] ?: return
        synchronized(bucket.stateLock) {
            bucket.recordSuccess(SystemClock.elapsedRealtime())
        }
    }

    private fun Bucket.recordSuccess(now: Long) {
        if (dynamicPenaltyMs <= 0L || now < cooldownUntilElapsedMs) return
        successStreak++
        if (successStreak >= 2) {
            dynamicPenaltyMs = (dynamicPenaltyMs / 2L).let { if (it < 150L) 0L else it }
            successStreak = 0
        }
    }

    fun reset(sourceId: Long) {
        val bucket = buckets[sourceId] ?: return
        synchronized(bucket.stateLock) {
            bucket.dynamicPenaltyMs = 0L
            bucket.successStreak = 0
            // Keep server cooldown and existing reservations; resetting statistics
            // must not create a second limiter for requests already in flight.
        }
    }

    fun resetAll() {
        buckets.keys.forEach(::reset)
    }
}
