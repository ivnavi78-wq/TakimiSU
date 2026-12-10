package eu.kanade.tachiyomi.data.library

import java.util.concurrent.atomic.AtomicLongArray

/** Run-local anonymous worker-time sums. Concurrent phases can overlap in wall time. */
internal class LibrarySourcePhaseTimings(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class Phase(val code: String) {
        LIMITER_WAIT("limiter_wait"),
        CHAPTER_SNAPSHOT("chapter_snapshot"),
        REMOTE_FETCH("remote_fetch"),
        LOCAL_APPLY("local_apply"),
        TITLE_REFRESH("title_refresh"),
    }

    private val totals = AtomicLongArray(Phase.entries.size)
    private val counts = AtomicLongArray(Phase.entries.size)

    fun start(): Long = clock()

    fun finish(phase: Phase, started: Long) {
        totals.addAndGet(phase.ordinal, (clock() - started).coerceAtLeast(0L))
        counts.incrementAndGet(phase.ordinal)
    }

    fun snapshot(): Map<String, LibraryUpdateSummary.PhaseTiming> = buildMap {
        for (phase in Phase.entries) {
            val count = counts.get(phase.ordinal)
            if (count > 0L) {
                put(phase.code, LibraryUpdateSummary.PhaseTiming(count, totals.get(phase.ordinal)))
            }
        }
    }
}

internal suspend fun <T> LibrarySourcePhaseTimings?.measurePhase(
    phase: LibrarySourcePhaseTimings.Phase,
    block: suspend () -> T,
): T {
    if (this == null) return block()
    val started = start()
    return try {
        block()
    } finally {
        finish(phase, started)
    }
}
