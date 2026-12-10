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
        val phase: SourcePhase,
        val elapsedMillis: Long,
    )

    data class Snapshot(
        val automatic: Boolean,
        val phase: Phase,
        val elapsedMillis: Long,
        val sources: List<SourceSnapshot>,
    ) {
        val total: Int get() = sources.sumOf { it.total }
        val processed: Int get() = sources.sumOf { it.processed }
        val active: Int get() = sources.sumOf { it.active }
        val deferred: Int get() = sources.sumOf { it.deferred }
    }

    private class Source(val total: Int) {
        var processed = 0
        var active = 0
        var deferred = 0
        var startedAt: Long? = null
        var finishedAt: Long? = null
    }

    private val sources = LinkedHashMap<Long, Source>()
    private var startedAt: Long? = null
    private var automatic = false
    private var phase = Phase.CHAPTERS
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    @Synchronized
    fun begin(queue: Map<Long, Int>, automatic: Boolean) {
        sources.clear()
        queue.forEach { (id, total) -> sources[id] = Source(total) }
        startedAt = clockMillis()
        this.automatic = automatic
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
    fun recordDeferred(id: Long) {
        sources[id]?.let { it.deferred++ }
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
            phase = phase,
            elapsedMillis = (now - start).coerceAtLeast(0L),
            sources = sources.map { (id, source) ->
                SourceSnapshot(
                    id = id,
                    total = source.total,
                    processed = source.processed,
                    active = source.active,
                    deferred = source.deferred,
                    phase = when {
                        source.finishedAt != null -> SourcePhase.FINISHED
                        source.startedAt != null -> SourcePhase.ACTIVE
                        else -> SourcePhase.WAITING
                    },
                    elapsedMillis = source.startedAt?.let { ((source.finishedAt ?: now) - it).coerceAtLeast(0L) } ?: 0L,
                )
            },
        )
    }

    @Synchronized
    fun clear() {
        sources.clear()
        startedAt = null
        _running.value = false
    }
}

internal val liveLibraryUpdate = LibraryUpdateLiveProgress()
