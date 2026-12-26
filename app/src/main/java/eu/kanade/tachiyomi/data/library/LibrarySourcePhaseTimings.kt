package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.LibraryCallCancellation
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
        METADATA_FAILED("remote_metadata_failed"),
        CHAPTERS_FAILED("remote_chapters_failed"),
        REMOTE_FAILED("remote_fetch_failed"),
        SNAPSHOT_FAILED("chapter_snapshot_failed"),
        APPLY_FAILED("local_apply_failed"),
        METADATA_404("remote_metadata_404"),
        CHAPTERS_404("remote_chapters_404"),
        METADATA_CANCELLED("remote_metadata_cancelled"),
        CHAPTERS_CANCELLED("remote_chapters_cancelled"),
        LOCAL_APPLY("local_apply"),
        TITLE_REFRESH("title_refresh"),
        // KMK -->
        ADAPTIVE_REFRESH("adaptive_refresh"),
        // KMK <--
    }

    private val totals = AtomicLongArray(Phase.entries.size)
    private val counts = AtomicLongArray(Phase.entries.size)

    // KMK --> Cap per-source memory and sort only once after the workers have stopped.
    private val remoteFailures = mutableMapOf<String, Int>()

    // Count observed HTTP responses separately from extension failures and title outcomes.
    fun recordNotFound(stage: LibraryCallCancellation.NotFoundStage) {
        val key = "response_404." + stage.name.lowercase()
        synchronized(remoteFailures) { remoteFailures[key] = (remoteFailures[key] ?: 0) + 1 }
    }

    fun recordFailure(stage: String, error: Exception) {
        val reason = if (error is LibraryFetchDeadline) "title_deadline" else SourceFailureSignal.remoteReason(error)
        val key = "$stage.$reason"
        synchronized(remoteFailures) {
            remoteFailures[key] = (remoteFailures[key] ?: 0) + 1
            if (stage == "fetch" && error is LibraryFetchDeadline) {
                if (error.idle) remoteFailures["deadline.idle"] = (remoteFailures["deadline.idle"] ?: 0) + 1
                val event = "deadline." + (error.lastHttpEvent?.name?.lowercase() ?: "unobserved")
                remoteFailures[event] = (remoteFailures[event] ?: 0) + 1
            }
        }
    }

    fun failureDetails(): Map<String, Int> = synchronized(remoteFailures) { remoteFailures.toMap() }

    val fetchTimings = LibraryFetchTimings()

    private val recentRemote = ArrayDeque<Long>()

    fun remoteLatency(): LibraryUpdateSummary.Latency? =
        synchronized(recentRemote) { LibraryUpdateSummary.Latency.from(recentRemote) }
    // KMK <--

    fun start(): Long = clock()

    fun finish(phase: Phase, started: Long) {
        // KMK --> Extra work is a subset of the same total, never another title outcome.
        val elapsed = (clock() - started).coerceAtLeast(0L)
        record(phase, elapsed)
        if (phase == Phase.ADAPTIVE_REFRESH) record(Phase.TITLE_REFRESH, elapsed)
        // KMK <--
    }

    fun recordRemotePart(part: CatalogueUpdatePlan.Part, elapsed: Long, failure: Exception?) {
        val details = part == CatalogueUpdatePlan.Part.DETAILS
        record(if (details) Phase.METADATA else Phase.CHAPTERS, elapsed)
        // KMK --> A cancelled sibling may carry the other request's HTTP failure as its cause.
        if (failure is CancellationException) {
            record(if (details) Phase.METADATA_CANCELLED else Phase.CHAPTERS_CANCELLED, elapsed)
        } else if (failure != null) {
            recordFailure(if (details) "metadata" else "chapters", failure)
            record(if (details) Phase.METADATA_FAILED else Phase.CHAPTERS_FAILED, elapsed)
            if (SourceFailureSignal.from(failure).httpCode == 404) record(if (details) Phase.METADATA_404 else Phase.CHAPTERS_404, elapsed)
        }
        // KMK <--
    }

    private fun record(phase: Phase, elapsed: Long) {
        // KMK -->
        if (phase == Phase.REMOTE_FETCH) {
            synchronized(recentRemote) {
                if (recentRemote.size == 4096) recentRemote.removeFirst()
                recentRemote.addLast(elapsed)
            }
        }
        // KMK <--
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
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        when (phase) {
            // KMK --> Parts and whole fetches overlap. Neither adds to the title failure count.
            LibrarySourcePhaseTimings.Phase.REMOTE_FETCH -> {
                recordFailure("fetch", e)
                finish(LibrarySourcePhaseTimings.Phase.REMOTE_FAILED, started)
            }
            // KMK <--
            LibrarySourcePhaseTimings.Phase.CHAPTER_SNAPSHOT -> finish(LibrarySourcePhaseTimings.Phase.SNAPSHOT_FAILED, started)
            LibrarySourcePhaseTimings.Phase.LOCAL_APPLY -> finish(LibrarySourcePhaseTimings.Phase.APPLY_FAILED, started)
            else -> Unit
        }
        throw e
    } finally {
        finish(phase, started)
    }
}
