package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process view of the current chapter update. No title IDs, URLs, persistence,
 * diagnostic consent changes or network queries. Only the visible UI samples snapshots.
 * LibraryUpdateJob serializes runs and freezes one aggregate result in its outer finally.
 * That result is process-local and replaced at the next run; no diagnostic consent is needed.
 */
internal class LibraryUpdateLiveProgress(
    // KMK --> Keep live, per-source and last-30% times on the same clock as the persisted run.
    private val uptimeMillis: (() -> Long)? = null,
    private val clockMillis: () -> Long,
    // KMK <--
) {
    enum class Phase { CHAPTERS, FINALIZING }

    enum class SourcePhase { WAITING, ACTIVE, FINISHED }

    // KMK -->
    enum class Completion { COMPLETED, CANCELLED, FAILED }

    data class ResultSnapshot(val snapshot: Snapshot, val completion: Completion)
    // KMK <--

    data class SourceSnapshot(
        val id: Long,
        val total: Int,
        val processed: Int,
        val active: Int,
        val deferred: Int,
        val successful: Int,
        val failed: Int,
        val skipped: Int,
        val deferredReasons: Map<String, Int>,
        val phase: SourcePhase,
        val elapsedMillis: Long,
        val queueWaitMillis: Long,
        val notFound: Int,
        val timedOut: Int,
    )

    data class Snapshot(
        val automatic: Boolean,
        val librarySize: Int?,
        val selectedScopeSize: Int?,
        val selectionScope: String?,
        val phase: Phase,
        val elapsedMillis: Long,
        val sources: List<SourceSnapshot>,
        // KMK --> In-memory only unless the user enabled the diagnostic report.
        val deepSleepMillis: Long,
        // KMK <--
    ) {
        val total: Int get() = sources.sumOf { it.total }
        val processed: Int get() = sources.sumOf { it.processed }
        val active: Int get() = sources.sumOf { it.active }
        val deferred: Int get() = sources.sumOf { it.deferred }
        val successful: Int get() = sources.sumOf { it.successful }
        val failed: Int get() = sources.sumOf { it.failed }
        val skipped: Int get() = sources.sumOf { it.skipped }
    }

    private class Source(val total: Int) {
        var active = 0
        var deferred = 0
        var successful = 0
        var failed = 0
        var notFound = 0
        var timedOut = 0
        var skipped = 0
        // KMK --> An outcome is terminal even if cancellation interrupts the following notification.
        val processed: Int get() = successful + failed + deferred + skipped
        // KMK <--
        val deferredReasons = mutableMapOf<String, Int>()
        var startedAt: Long? = null
        var finishedAt: Long? = null
    }

    private val sources = LinkedHashMap<Long, Source>()
    private var startedAt: Long? = null
    // KMK -->
    private var startedUptime = 0L
    // KMK <--
    private var automatic = false
    private var librarySize: Int? = null
    private var selectedScopeSize: Int? = null
    private var selectionScope: String? = null
    private var phase = Phase.CHAPTERS
    // KMK -->
    private var total = 0
    private var completed = 0
    private var tail: LibraryUpdateSummary.Tail? = null

    @Synchronized
    fun tailSnapshot() = tail

    // Called under the same lock as each terminal outcome, even when cancellation follows.
    private fun onOutcome() {
        completed++
        if (completed == total) {
            tail = tail?.let { it.copy(durationMillis = (clockMillis() - checkNotNull(startedAt) - it.reachedAtMillis).coerceAtLeast(0L)) }
        } else if (tail == null && completed * 10L >= total * 7L) {
            val remaining = sources.values.map { it.total - it.processed }.filter { it > 0 }
            tail = LibraryUpdateSummary.Tail(
                reachedAtMillis = (clockMillis() - checkNotNull(startedAt)).coerceAtLeast(0L),
                remaining = total - completed,
                sources = remaining.size,
                largestQueue = remaining.maxOrNull() ?: 0,
            )
        }
    }
    // KMK <--
    // KMK -->
    private val _result = MutableStateFlow<ResultSnapshot?>(null)
    val result = _result.asStateFlow()
    // KMK <--
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    @Synchronized
    fun begin(
        queue: Map<Long, Int>,
        automatic: Boolean,
        librarySize: Int? = null,
        selectedScopeSize: Int? = null,
        selectionScope: String? = null,
    ) {
        sources.clear()
        // KMK -->
        _result.value = null
        // KMK <--
        queue.forEach { (id, total) -> sources[id] = Source(total) }
        // KMK -->
        total = queue.values.sum()
        completed = 0
        tail = null
        // KMK <--
        startedAt = clockMillis()
        // KMK -->
        startedUptime = uptimeMillis?.invoke() ?: 0L
        // KMK <--
        this.automatic = automatic
        this.librarySize = librarySize
        this.selectedScopeSize = selectedScopeSize
        this.selectionScope = selectionScope
        phase = Phase.CHAPTERS
        _running.value = true
    }

    @Synchronized
    fun startSource(id: Long) {
        sources[id]?.let { it.startedAt = clockMillis() }
    }

    @Synchronized
    fun startTitle(id: Long) {
        sources[id]?.let { it.active++ }
    }

    @Synchronized
    fun endTitle(id: Long) {
        // KMK --> Progress is derived from recorded terminal outcomes, not cleanup completion.
        sources[id]?.let { it.active-- }
        // KMK <--
    }

    @Synchronized
    fun recordDeferred(id: Long, reason: String) {
        sources[id]?.let {
            it.deferred++
            // Only recognized aggregate reason codes; never retain raw messages.
            val code = if (reason in knownDeferralReasons) reason else "other"
            it.deferredReasons[code] = (it.deferredReasons[code] ?: 0) + 1
            onOutcome()
        }
    }

    @Synchronized
    fun recordSuccess(id: Long) {
        sources[id]?.let {
            it.successful++
            onOutcome()
        }
    }

    @Synchronized
    fun recordFailure(id: Long, httpCode: Int? = null, timedOut: Boolean = false) {
        sources[id]?.let { source ->
            source.failed++
            if (httpCode == 404) source.notFound++
            if (timedOut) source.timedOut++
            onOutcome()
        }
    }

    @Synchronized
    fun recordSkipped(id: Long) {
        sources[id]?.let {
            it.skipped++
            onOutcome()
        }
    }

    @Synchronized
    fun finishSource(id: Long) {
        sources[id]?.let { it.finishedAt = clockMillis() }
    }

    @Synchronized
    fun finishChapterPhase() {
        phase = Phase.FINALIZING
    }

    @Synchronized
    fun snapshot(): Snapshot? {
        val start = startedAt ?: return null
        // KMK -->
        val now = clockMillis()
        val elapsed = (now - start).coerceAtLeast(0L)
        val awake = uptimeMillis?.let { (it() - startedUptime).coerceIn(0L, elapsed) } ?: elapsed
        // KMK <--
        return Snapshot(
            automatic = automatic,
            librarySize = librarySize,
            selectedScopeSize = selectedScopeSize,
            selectionScope = selectionScope,
            phase = phase,
            // KMK -->
            elapsedMillis = elapsed,
            deepSleepMillis = elapsed - awake,
            // KMK <--
            sources = sources.map { (id, source) ->
                SourceSnapshot(
                    id = id,
                    total = source.total,
                    processed = source.processed,
                    active = source.active,
                    deferred = source.deferred,
                    successful = source.successful,
                    failed = source.failed,
                    notFound = source.notFound,
                    timedOut = source.timedOut,
                    skipped = source.skipped,
                    deferredReasons = source.deferredReasons.toMap(),
                    phase = when {
                        source.finishedAt != null -> SourcePhase.FINISHED
                        source.startedAt != null -> SourcePhase.ACTIVE
                        else -> SourcePhase.WAITING
                    },
                    elapsedMillis = source.startedAt?.let { ((source.finishedAt ?: now) - it).coerceAtLeast(0L) } ?: 0L,
                    queueWaitMillis = ((source.startedAt ?: source.finishedAt ?: now) - start).coerceAtLeast(0L),
                )
            },
        )
    }

    // KMK -->
    @Synchronized
    fun lastResult(): ResultSnapshot? = _result.value

    @Synchronized
    fun finish(completion: Completion) {
        val finalSnapshot = snapshot()?.let { ResultSnapshot(it, completion) }
        clear()
        _result.value = finalSnapshot
    }
    // KMK <--

    @Synchronized
    fun clear() {
        sources.clear()
        startedAt = null
        tail = null
        librarySize = null
        selectedScopeSize = null
        selectionScope = null
        // KMK -->
        _result.value = null
        // KMK <--
        _running.value = false
    }
}

private val knownDeferralReasons = setOf(
    "offline",
    "source_cooldown",
    "rate_limit_cooldown",
    "challenge_cooldown",
    "host_cooldown",
    "server_retry_after",
    "circuit_breaker",
    "limiter_defer",
    "rate_limit",
    "challenge",
    "access_denied",
)

// KMK -->
internal val liveLibraryUpdate = LibraryUpdateLiveProgress(
    uptimeMillis = { android.os.SystemClock.uptimeMillis() },
    clockMillis = { android.os.SystemClock.elapsedRealtime() },
)
// KMK <--
