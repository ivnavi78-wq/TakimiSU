package eu.kanade.tachiyomi.network

/** Authentication failures are not evidence that a public chapter is unreadable.
 * Pause only unattended work after repeated failures in a short window.
 * Caller serializes access using the source bucket lock.
 */
internal class BackgroundAuthBackoff {
    private var firstFailure = 0L
    private var failures = 0
    private var until = 0L

    fun remaining(now: Long): Long = (until - now).coerceAtLeast(0L)

    fun failure(now: Long) {
        if (remaining(now) > 0L) return
        if (failures == 0 || now - firstFailure !in 0L..60_000L) {
            firstFailure = now
            failures = 0
        }
        failures++
        if (failures >= 3) {
            until = now + 120_000L
            failures = 0
        }
    }

    fun success(now: Long) {
        if (remaining(now) == 0L) failures = 0
    }
}
