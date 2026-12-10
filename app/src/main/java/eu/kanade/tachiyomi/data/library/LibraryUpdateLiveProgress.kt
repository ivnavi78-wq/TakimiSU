package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process view of the current chapter update. No title IDs, URLs, persistence,
 * diagnostic consent changes or network queries. Only the visible UI samples snapshots.
 * LibraryUpdateJob serializes runs and clears this state in its outer finally.
 */
internal class LibraryUpdateLiveProgress(
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class Phase { CHAPTERS, FINALIZING }

    enum class SourcePhase { WAITING, ACTIVE, FINISHED }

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
    )

    data class Snapshot(
        val automatic: Boolean,
        val librarySize: Int?,
        val selectedScopeSize: Int?,
        val selectionScope: String?,
        val phase: Phase,
        val elapsedMillis: Long,
        val sources: List<SourceSnapshot>,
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
        var processed = 0
        var active = 0
        var deferred = 0
        var successful = 0
        var failed = 0
        var skipped = 0
        val deferredReasons = mutableMapOf<String, Int>()
        var startedAt: Long? = null
        var finishedAt: Long? = null
    }

    private val sources = LinkedHashMap<Long, Source>()
    private var startedAt: Long? = null
    private var automatic = false
    private var librarySize: Int? = null
    private var selectedScopeSize: Int? = null
    private var selectionScope: String? = null
    private var phase = Phase.CHAPTERS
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
        queue.forEach { (id, total) -> sources[id] = Source(total) }
        startedAt = clockMillis()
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
    fun endTitle(id: Long, processed: Boolean) {
        sources[id]?.let {
            it.active--
            if (processed) it.processed++
        }
    }

    @Synchronized
    fun recordDeferred(id: Long, reason: String) {
        sources[id]?.let {
            it.deferred++
            // Only recognized aggregate reason codes; never retain raw messages.
            val code = if (reason in knownDeferralReasons) reason else "other"
            it.deferredReasons[code] = (it.deferredReasons[code] ?: 0) + 1
        }
    }

    @Synchronized
    fun recordSuccess(id: Long) {
        sources[id]?.let { it.successful++ }
    }

    @Synchronized
    fun recordFailure(id: Long) {
        sources[id]?.let { it.failed++ }
    }

    @Synchronized
    fun recordSkipped(id: Long) {
        sources[id]?.let { it.skipped++ }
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
        val now = clockMillis()
        return Snapshot(
            automatic = automatic,
            librarySize = librarySize,
            selectedScopeSize = selectedScopeSize,
            selectionScope = selectionScope,
            phase = phase,
            elapsedMillis = (now - start).coerceAtLeast(0L),
            sources = sources.map { (id, source) ->
                SourceSnapshot(
                    id = id,
                    total = source.total,
                    processed = source.processed,
                    active = source.active,
                    deferred = source.deferred,
                    successful = source.successful,
                    failed = source.failed,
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

    @Synchronized
    fun clear() {
        sources.clear()
        startedAt = null
        librarySize = null
        selectedScopeSize = null
        selectionScope = null
        _running.value = false
    }
}

private val knownDeferralReasons = setOf(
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

internal val liveLibraryUpdate = LibraryUpdateLiveProgress()
