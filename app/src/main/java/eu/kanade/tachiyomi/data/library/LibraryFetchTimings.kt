package eu.kanade.tachiyomi.data.library

// KMK -->
import android.os.SystemClock
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import kotlinx.serialization.Serializable

/** Aggregate per title fetch. Parallel fetches may cross the same sleep interval, so never sum those gaps. */
@Serializable
internal data class LibraryFetchReport(
    val samples: Int,
    val maxElapsedMs: Long,
    val maxAwakeMs: Long,
    val withSleep: Int,
    val maxSleepMs: Long,
    val deadlines: Int,
    val lateWhileAwake: Int,
    val maxOverrunMs: Long,
    val cancellations: Int,
    val slowCancellations: Int,
    val maxCancellationMs: Long,
    val successfulAfter20s: Int = 0,
    val completedHttpCalls: Int = 0,
)

internal class LibraryFetchTimings(
    private val elapsed: () -> Long = { SystemClock.elapsedRealtime() },
    private val awake: () -> Long = { SystemClock.uptimeMillis() },
) {
    private var samples = 0
    private var slowSuccesses = 0
    private val completedCalls = java.util.concurrent.atomic.AtomicInteger()
    private var maxElapsed = 0L
    private var maxAwake = 0L
    private var withSleep = 0
    private var maxSleep = 0L
    private var deadlines = 0
    private var late = 0
    private var maxOverrun = 0L
    private var cancellations = 0
    private var slowCancellations = 0
    private var maxCancellation = 0L

    inner class Sample(private val budget: Long) {
        private val started = elapsed()
        private val startedAwake = awake()

        @Volatile
        private var cancellingAt: Long? = null

        @Volatile
        private var lastEvent: LibraryCallCancellation.Event? = null

        @Volatile
        var lastEventAtCancellation: LibraryCallCancellation.Event? = null
            private set

        fun httpEvent(event: LibraryCallCancellation.Event) {
            if (event == LibraryCallCancellation.Event.COMPLETE) completedCalls.incrementAndGet()
            lastEvent = event
        }

        fun cancelling() {
            lastEventAtCancellation = lastEvent
            cancellingAt = awake()
        }

        fun finish(deadline: Boolean, successful: Boolean = false) {
            val endAwake = awake()
            val total = (elapsed() - started).coerceAtLeast(0L)
            val active = (endAwake - startedAwake).coerceAtLeast(0L)
            val gap = (total - active).coerceAtLeast(0L)
            val overrun = if (budget > 0L) (active - budget).coerceAtLeast(0L) else 0L
            val cleanup = cancellingAt?.let { (endAwake - it).coerceAtLeast(0L) }
            synchronized(this@LibraryFetchTimings) {
                samples++
                if (successful && active >= 20_000L) slowSuccesses++
                maxElapsed = maxOf(maxElapsed, total)
                maxAwake = maxOf(maxAwake, active)
                if (gap >= 100L) withSleep++
                maxSleep = maxOf(maxSleep, gap)
                if (deadline) deadlines++
                if (overrun > 250L) late++
                maxOverrun = maxOf(maxOverrun, overrun)
                if (cleanup != null) {
                    cancellations++
                    if (cleanup > 250L) slowCancellations++
                    maxCancellation = maxOf(maxCancellation, cleanup)
                }
            }
        }
    }

    @Synchronized
    fun report() = if (samples == 0) {
        null
    } else {
        LibraryFetchReport(
            samples, maxElapsed, maxAwake, withSleep, maxSleep, deadlines,
            late, maxOverrun, cancellations, slowCancellations, maxCancellation, slowSuccesses, completedCalls.get(),
        )
    }
}
// KMK <--
