package eu.kanade.tachiyomi.data

/** Avoid a scheduled operation immediately repeating a recent manual/automatic attempt. */
internal object AutomaticWorkPolicy {
    private const val RECENT_WINDOW_MS = 10 * 60_000L

    fun recentAttempt(last: Long, now: Long): Boolean =
        last > 0L && now >= last && now - last < RECENT_WINDOW_MS
}
