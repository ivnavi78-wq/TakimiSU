package eu.kanade.tachiyomi.ui.reader

import android.os.SystemClock
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException

internal fun Throwable.readerCooldown(): Throwable? =
    generateSequence(this) { cause -> cause.cause?.takeUnless { it === cause } }
        .take(8)
        .firstOrNull { it is SourceRateLimiter.SourceCooldownException || it is HostCooldownException }

internal fun Throwable.readerCooldownRemainingMillis(): Long = when (this) {
    // KMK -->
    is SourceRateLimiter.SourceCooldownException -> maxOf(
        SourceRateLimiter.remainingCooldownMillis(sourceId),
        hostDeadlineMillis?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0L) } ?: 0L,
    )
    // KMK <--
    is HostCooldownException -> (untilElapsedMillis - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    else -> 0L
}
