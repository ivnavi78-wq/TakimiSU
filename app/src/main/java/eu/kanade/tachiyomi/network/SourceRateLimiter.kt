package eu.kanade.tachiyomi.network

import android.os.SystemClock
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class SourceRequestPriority(val baseDelayMs: Long) {
    READER(0L),
    USER_ACTION(200L),
    BACKGROUND(650L),
}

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

        @Volatile
        var dynamicPenaltyMs: Long = 0L
        var successStreak: Int = 0
        val backgroundAuth = BackgroundAuthBackoff()
        val activeReaderRequests = AtomicInteger(0)
    }

    private val buckets = ConcurrentHashMap<Long, Bucket>()

    private fun bucketFor(sourceId: Long): Bucket = buckets.computeIfAbsent(sourceId) { Bucket() }

    class SourceCooldownException(val sourceId: Long, val remainingMillis: Long) :
        Exception("Source is cooling down")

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
                    val serverWait = (bucket.cooldownUntilElapsedMs - now).coerceAtLeast(0L)
                    val authWait = if (priority == SourceRequestPriority.BACKGROUND) bucket.backgroundAuth.remaining(now) else 0L
                    val cooldownWait = maxOf(serverWait, authWait)
                    if (cooldownWait > 0L) {
                        if (deferOnCooldown) throw SourceCooldownException(sourceId, cooldownWait)
                        cooldownWait
                    } else if (priority == SourceRequestPriority.BACKGROUND && bucket.activeReaderRequests.get() > 0 &&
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
                                else -> (priority.baseDelayMs + bucket.dynamicPenaltyMs)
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
                val result = block()
                if (priority == SourceRequestPriority.BACKGROUND) {
                    synchronized(bucket.stateLock) { bucket.backgroundAuth.success(SystemClock.elapsedRealtime()) }
                }
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val hostCooldown = generateSequence<Throwable>(e) { cause ->
                    cause.cause?.takeUnless { it === cause }
                }.take(8).filterIsInstance<HostCooldownException>().firstOrNull()
                if (hostCooldown != null) {
                    synchronized(bucket.stateLock) {
                        bucket.cooldownUntilElapsedMs = maxOf(
                            bucket.cooldownUntilElapsedMs,
                            hostCooldown.untilElapsedMillis,
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    throw SourceCooldownException(sourceId, remainingCooldownMillis(sourceId))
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
        priority: SourceRequestPriority = SourceRequestPriority.BACKGROUND,
    ) {
        if (!signal.deferred && signal.authentication && !signal.challenge && !signal.rateLimited && !signal.sourceWideAccessDenied) {
            if (priority == SourceRequestPriority.BACKGROUND) {
                val bucket = bucketFor(sourceId)
                synchronized(bucket.stateLock) { bucket.backgroundAuth.failure(SystemClock.elapsedRealtime()) }
            }
            return
        }
        val code = signal.protectionCode ?: return
        onResponseCode(sourceId, code, sourceWideAccessDenied = signal.sourceWideAccessDenied)
    }

    fun onResponseCode(
        sourceId: Long,
        httpCode: Int,
        retryAfterMillis: Long? = null,
        sourceWideAccessDenied: Boolean = httpCode == 403,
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
                    bucket.cooldownUntilElapsedMs = maxOf(
                        bucket.cooldownUntilElapsedMs,
                        SystemClock.elapsedRealtime() + maxOf(RATE_LIMIT_COOLDOWN_MS, retryAfterMillis?.coerceIn(0L, Long.MAX_VALUE / 2) ?: 0L),
                    )
                }
                401, 403 -> {
                    bucket.successStreak = 0
                    if (sourceWideAccessDenied) {
                        bucket.cooldownUntilElapsedMs = maxOf(
                            bucket.cooldownUntilElapsedMs,
                            SystemClock.elapsedRealtime() + ACCESS_DENIED_COOLDOWN_MS,
                        )
                    } else {
                        // Authentication failure is not proof that every title is blocked.
                        bucket.dynamicPenaltyMs = (bucket.dynamicPenaltyMs + 500L).coerceAtMost(MAX_INTERVAL_MS)
                    }
                }
                503, 502, 504 -> {
                    bucket.successStreak = 0
                    bucket.dynamicPenaltyMs = (bucket.dynamicPenaltyMs + 500L).coerceAtMost(MAX_INTERVAL_MS)
                    if (retryAfterMillis != null && retryAfterMillis > 0) {
                        bucket.cooldownUntilElapsedMs = maxOf(
                            bucket.cooldownUntilElapsedMs,
                            SystemClock.elapsedRealtime() + retryAfterMillis.coerceAtMost(Long.MAX_VALUE / 2),
                        )
                    }
                }
                in 200..299 -> {
                    if (bucket.dynamicPenaltyMs > 0L && SystemClock.elapsedRealtime() >= bucket.cooldownUntilElapsedMs) {
                        bucket.successStreak++
                        if (bucket.successStreak >= 2) {
                            bucket.dynamicPenaltyMs = (bucket.dynamicPenaltyMs / 2L).let { if (it < 150L) 0L else it }
                            bucket.successStreak = 0
                        }
                    }
                }
            }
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
