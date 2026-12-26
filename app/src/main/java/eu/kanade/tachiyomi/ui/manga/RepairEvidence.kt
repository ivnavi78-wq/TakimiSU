package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.network.SourceFailureSignal
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** Two independent observations, scoped to the exact local identity. Not persisted across restart. */
internal class RepairEvidence(private val maxEntries: Int = 1000) {
    private data class Failure(val category: RadarErrorCategory, val firstElapsed: Long)
    private val failures = LinkedHashMap<Triple<Long, Long, String>, Failure>()

    /** Ownership is independent of evidence invalidation, and release is token-scoped. */
    class Lease internal constructor(
        internal val mangaId: Long,
        internal val sourceId: Long,
        internal val url: String,
        internal val category: RadarErrorCategory,
    ) {
        internal var valid = true
    }
    private val active = mutableMapOf<Long, Lease>()

    class Probe internal constructor(
        internal val mangaId: Long,
        internal val sourceId: Long,
        internal val url: String,
        internal val startedAt: Long,
    ) {
        internal var valid = true
    }
    private val probes = mutableMapOf<Long, Probe>()

    /** A probe belongs to one actual source lookup/fetch, not a cached error message. */
    @Synchronized
    fun startProbe(mangaId: Long, sourceId: Long, url: String, now: Long): Probe? {
        if (mangaId <= 0L || url.isBlank() || now < 0L || mangaId in probes || mangaId in active) return null
        return Probe(mangaId, sourceId, url, now).also { probes[mangaId] = it }
    }

    @Synchronized
    fun completeProbe(probe: Probe, category: RadarErrorCategory?, now: Long): Lease? {
        if (probes[probe.mangaId] !== probe) return null
        probes.remove(probe.mangaId)
        if (!probe.valid || now < probe.startedAt) return null
        val key = Triple(probe.mangaId, probe.sourceId, probe.url)
        val previous = failures[key]
        // A reversed clock or expired evidence cannot authorize a repair even if
        // the next response arrives much later.
        if (previous != null && !RadarHealthPolicy.isRecent(previous.firstElapsed, probe.startedAt)) {
            failures.remove(key)
        } else if (category != null && previous?.category == category &&
            probe.startedAt - previous.firstElapsed in 0L until 60_000L
        ) {
            return null
        }
        return begin(probe.mangaId, probe.sourceId, probe.url, category, now)
    }

    @Synchronized
    fun abandonProbe(probe: Probe) {
        if (probes[probe.mangaId] === probe) probes.remove(probe.mangaId)
    }

    @Synchronized
    fun begin(mangaId: Long, sourceId: Long, url: String, category: RadarErrorCategory?, now: Long): Lease? {
        active[mangaId]?.let {
            if (it.sourceId != sourceId || it.url != url || it.category != category) it.valid = false
            return null
        }
        if (!observe(mangaId, sourceId, url, category, now) || category == null) return null
        return Lease(mangaId, sourceId, url, category).also { active[mangaId] = it }
    }

    @Synchronized
    fun isCurrent(lease: Lease): Boolean = active[lease.mangaId] === lease && lease.valid

    /** Serialize the final non-suspending mutation with evidence revocation. */
    @Synchronized
    fun commitIfCurrent(lease: Lease, commit: () -> Boolean): Boolean {
        if (!isCurrent(lease)) return false
        return try {
            commit()
        } finally {
            lease.valid = false
        }
    }

    @Synchronized
    fun finish(lease: Lease) {
        if (active[lease.mangaId] === lease) active.remove(lease.mangaId)
    }

    @Synchronized
    fun observe(mangaId: Long, sourceId: Long, url: String, category: RadarErrorCategory?, now: Long): Boolean {
        active[mangaId]?.let {
            if (it.sourceId != sourceId || it.url != url || it.category != category) it.valid = false
            return false
        }
        val key = Triple(mangaId, sourceId, url)
        // A new identity must not inherit earlier observations for this manga.
        failures.keys.removeAll { it.first == mangaId && it != key }
        if (mangaId <= 0L || url.isBlank() || now < 0L ||
            category == null || category == RadarErrorCategory.TEMPORARY_OR_AUTH
        ) {
            failures.remove(key)
            return false
        }
        val previous = failures[key]
        if (previous != null && previous.category == category &&
            RadarHealthPolicy.isRecent(previous.firstElapsed, now)
        ) {
            if (now - previous.firstElapsed < 60_000L) return false
            // Consume authorization: a failed replacement cannot repeatedly launch a scan
            // using the same old evidence.
            failures.remove(key)
            return true
        }
        failures[key] = Failure(category, now)
        while (failures.size > maxEntries.coerceAtLeast(1)) failures.remove(failures.keys.first())
        return false
    }

    @Synchronized
    fun clear(mangaId: Long) {
        active[mangaId]?.valid = false
        probes[mangaId]?.valid = false
        failures.keys.removeAll { it.first == mangaId }
    }
}

internal object AutomaticRepairPolicy {
    fun category(error: Throwable?, sourceMissing: Boolean, coolingDown: Boolean): RadarErrorCategory? {
        if (coolingDown) return null
        if (error == null) return RadarErrorCategory.DEAD_OR_MISSING_SOURCE.takeIf { sourceMissing }
        val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        // KMK --> A nested whole-call timeout must veto a misleading outer 404.
        if (SourceFailureSignal.isTimeout(error) || causes.any { it is CancellationException }) return null
        // KMK <--
        val signal = SourceFailureSignal.from(error)
        if (signal.deferred || signal.authentication || signal.challenge || signal.rateLimited ||
            signal.httpCode in setOf(401, 403, 429, 451) || signal.httpCode?.let { it in 500..599 } == true
        ) {
            return null
        }
        val kinds = causes.map { RadarErrorPolicy.classify(it.message.orEmpty()) }
        if (kinds.any {
                // KMK --> A generic login hint on a missing page never establishes a broken URL.
                it == RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT ||
                    // KMK <--
                    it == RadarErrorPolicy.Kind.ACCESS_RESTRICTED || it == RadarErrorPolicy.Kind.AUTH_REQUIRED ||
                    it == RadarErrorPolicy.Kind.EMPTY_CHAPTERS || it == RadarErrorPolicy.Kind.TEMPORARY_NETWORK
            }
        ) {
            return null
        }
        if (causes.any { it is IOException && it.cause == null && RadarErrorPolicy.classify(it.message.orEmpty()) == RadarErrorPolicy.Kind.UNKNOWN }) return null
        // Only the local source-manager lookup can establish a missing extension.
        if (sourceMissing) return RadarErrorCategory.DEAD_OR_MISSING_SOURCE
        return RadarErrorCategory.URL_OR_404.takeIf { RadarErrorPolicy.Kind.URL_CHANGED in kinds }
    }
}
