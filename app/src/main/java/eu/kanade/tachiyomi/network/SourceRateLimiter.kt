package eu.kanade.tachiyomi.network

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private class Bucket {
        val mutex = Mutex()
        val stateLock = Any()
        var nextAllowedElapsedMs: Long = 0L
        @Volatile
        var dynamicPenaltyMs: Long = 0L
        var successStreak: Int = 0
        val activeReaderRequests = AtomicInteger(0)
    }

    private val buckets = ConcurrentHashMap<Long, Bucket>()

    private fun bucketFor(sourceId: Long): Bucket = buckets.computeIfAbsent(sourceId) { Bucket() }

    suspend fun <T> withPermit(
        sourceId: Long,
        priority: SourceRequestPriority,
        block: suspend () -> T,
    ): T {
        val bucket = bucketFor(sourceId)
        if (priority == SourceRequestPriority.READER) {
            bucket.activeReaderRequests.incrementAndGet()
        }
        try {
            // Фоновый Радар/обновление уступает, пока пользователь активно грузит страницы с этого источника
            if (priority == SourceRequestPriority.BACKGROUND && bucket.activeReaderRequests.get() > 0) {
                delay(450L)
            }

            val waitMs = if (priority == SourceRequestPriority.READER && bucket.dynamicPenaltyMs == 0L) {
                0L
            } else {
                bucket.mutex.withLock {
                    val now = SystemClock.elapsedRealtime()
                    val effectiveStep = when (priority) {
                        SourceRequestPriority.READER -> (bucket.dynamicPenaltyMs / 4L)
                            .coerceAtMost(READER_CAP_MS)
                        else -> (priority.baseDelayMs + bucket.dynamicPenaltyMs)
                            .coerceAtMost(MAX_INTERVAL_MS)
                    }
                    val maxScheduled = now + MAX_INTERVAL_MS
                    val scheduled = maxOf(now, bucket.nextAllowedElapsedMs).coerceAtMost(maxScheduled)
                    bucket.nextAllowedElapsedMs = (scheduled + effectiveStep).coerceAtMost(maxScheduled + effectiveStep)
                    (scheduled - now).coerceAtLeast(0L)
                }
            }

            if (waitMs > 0L) {
                delay(waitMs)
            }

            return block()
        } finally {
            if (priority == SourceRequestPriority.READER) {
                bucket.activeReaderRequests.decrementAndGet()
            }
        }
    }

    fun onResponseCode(sourceId: Long, httpCode: Int) {
        val bucket = buckets[sourceId] ?: return
        synchronized(bucket.stateLock) {
            when (httpCode) {
            429 -> {
                bucket.successStreak = 0
                bucket.dynamicPenaltyMs = if (bucket.dynamicPenaltyMs == 0L) {
                    900L
                } else {
                    (bucket.dynamicPenaltyMs * 2L).coerceAtMost(MAX_INTERVAL_MS)
                }
            }
            503, 502, 504 -> {
                bucket.successStreak = 0
                bucket.dynamicPenaltyMs = (bucket.dynamicPenaltyMs + 500L).coerceAtMost(MAX_INTERVAL_MS)
            }
            in 200..299 -> {
                if (bucket.dynamicPenaltyMs > 0L) {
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
        buckets.remove(sourceId)
    }

    fun resetAll() {
        buckets.clear()
    }
}