package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.source.CatalogueUpdatePlan
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicLongArray

/** Run-local anonymous worker-time sums. Concurrent phases can overlap in wall time. */
internal class LibrarySourcePhaseTimings(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class Phase(val code: String) {
        LIMITER_WAIT("limiter_wait"),
        CHAPTER_SNAPSHOT("chapter_snapshot"),
        REMOTE_FETCH("remote_fetch"),
        METADATA("remote_metadata"),
        CHAPTERS("remote_chapters"),
        METADATA_404("remote_metadata_404"),
        CHAPTERS_404("remote_chapters_404"),
        METADATA_CANCELLED("remote_metadata_cancelled"),
        CHAPTERS_CANCELLED("remote_chapters_cancelled"),
        LOCAL_APPLY("local_apply"),
        TITLE_REFRESH("title_refresh"),
    }

    private val totals = AtomicLongArray(Phase.entries.size)
    private val counts = AtomicLongArray(Phase.entries.size)

    fun start(): Long = clock()

    fun finish(phase: Phase, started: Long) {
        record(phase, (clock() - started).coerceAtLeast(0L))
    }

    fun recordRemotePart(part: CatalogueUpdatePlan.Part, elapsed: Long, failure: Exception?) {
        val details = part == CatalogueUpdatePlan.Part.DETAILS
        record(if (details) Phase.METADATA else Phase.CHAPTERS, elapsed)
        // KMK --> A cancelled sibling may carry the other request's HTTP failure as its cause.
        if (failure is CancellationException) {
            record(if (details) Phase.METADATA_CANCELLED else Phase.CHAPTERS_CANCELLED, elapsed)
        } else if (failure != null && SourceFailureSignal.from(failure).httpCode == 404) {
            record(if (details) Phase.METADATA_404 else Phase.CHAPTERS_404, elapsed)
        }
        // KMK <--
    }

    private fun record(phase: Phase, elapsed: Long) {
        totals.addAndGet(phase.ordinal, elapsed)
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
