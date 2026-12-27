package eu.kanade.tachiyomi.ui.manga

import tachiyomi.domain.chapter.service.ChapterCoverage
import tachiyomi.domain.chapter.service.ChapterIdentity

// KMK -->
enum class RadarReviewReason { NUMBERING, MISSING_BOUNDARY, MISSING_NEXT, MULTIPLE_LINKS }

internal object RadarChapterPolicy {
    /** A read-only suggestion must not grant permission to repair a link or transfer progress. */
    data class Continuation(val count: Int = 0, val review: RadarReviewReason? = null)

    class Series(keys: List<ChapterIdentity.Key>) {
        val maximum = RadarChapterPolicy.maximum(keys) ?: 0.0
        private val whole = hashSetOf<Int>()
        private val scope = keys.firstOrNull { it.kind == ChapterIdentity.Kind.WHOLE && it.number?.signum() == 1 }
        private var mixed = false
        private var uncertainEnd = false

        init {
            val ambiguous = hashSetOf<Int>()
            for (key in keys) {
                if (key.kind == ChapterIdentity.Kind.EXTRA) continue
                val number = key.number?.toDouble() ?: continue
                if (number <= 0.0 || number >= 10_000.0) continue
                if (key.season != scope?.season || key.volume != scope?.volume) mixed = true
                when (key.kind) {
                    ChapterIdentity.Kind.WHOLE -> whole.add(number.toInt())
                    ChapterIdentity.Kind.PART, ChapterIdentity.Kind.UNKNOWN -> {
                        if (number >= maximum) uncertainEnd = true
                        ambiguous.add(number.toInt())
                    }
                    else -> Unit
                }
            }
            whole.removeAll(ambiguous)
        }

        fun continuationIn(remote: Series): Continuation {
            if (remote.maximum <= maximum) return Continuation()
            val boundary = maximum.toInt()
            val incompatible = Continuation(review = RadarReviewReason.NUMBERING)
            if (mixed || remote.mixed || uncertainEnd || maximum != boundary.toDouble() || boundary !in whole) return incompatible
            if (scope?.season != remote.scope?.season) return incompatible
            if (boundary !in remote.whole) return Continuation(review = RadarReviewReason.MISSING_BOUNDARY)
            // Only align a default volume label with an unlabelled series on a shared consecutive pair.
            if (scope?.volume != remote.scope?.volume) {
                if (scope?.season != null || setOf(scope?.volume, remote.scope?.volume) != setOf(null, 1)) return incompatible
                if (boundary - 1 !in whole || boundary - 1 !in remote.whole) return incompatible
            }
            val count = ChapterCoverage.contiguousAhead(whole, remote.whole)
            return if (count > 0) Continuation(count) else Continuation(review = RadarReviewReason.MISSING_NEXT)
        }
    }
    // KMK <--

    /** The stricter whole-list rule still applies to gap filling and automatic repairs. */
    fun wholeNumbers(keys: List<ChapterIdentity.Key>): Set<Int> {
        if (keys.any {
                it.season != null || it.volume != null ||
                    it.kind !in setOf(ChapterIdentity.Kind.WHOLE, ChapterIdentity.Kind.EXTRA)
            }
        ) {
            return emptySet()
        }
        return ChapterCoverage.unscopedWholeNumbers(keys)
    }

    /** A bare numeric interval cannot distinguish repeated seasons or split parts. */
    // KMK -->
    fun supportsNumericRange(keys: List<ChapterIdentity.Key>): Boolean {
        val volume = keys.firstOrNull { it.kind == ChapterIdentity.Kind.WHOLE || it.kind == ChapterIdentity.Kind.FRACTION }?.volume
        if (volume != null && volume != 1) return false
        return keys.none {
            it.season != null || it.kind == ChapterIdentity.Kind.PART ||
                (it.kind != ChapterIdentity.Kind.EXTRA && it.number != null && it.volume != volume)
        }
    }

    fun isNumericChapter(key: ChapterIdentity.Key, number: Double, allowDefaultVolume: Boolean = false): Boolean =
        key.season == null && (key.volume == null || (allowDefaultVolume && key.volume == 1)) &&
            (key.kind == ChapterIdentity.Kind.WHOLE || key.kind == ChapterIdentity.Kind.FRACTION) &&
            number.isFinite() && key.number?.toDouble() == number
    // KMK <--

    fun maximum(keys: List<ChapterIdentity.Key>): Double? =
        keys.asSequence()
            .filter { it.kind == ChapterIdentity.Kind.WHOLE || it.kind == ChapterIdentity.Kind.FRACTION }
            .mapNotNull { it.number?.toDouble() }
            .filter { it.isFinite() && it > 0.0 && it < 10_000.0 }
            .maxOrNull()

    /** A replacement must cover the verified boundary, not merely have a larger row count. */
    fun coversBoundary(local: List<ChapterIdentity.Key>, remote: List<ChapterIdentity.Key>): Boolean {
        val localNumbers = wholeNumbers(local)
        val remoteNumbers = wholeNumbers(remote)
        val boundary = localNumbers.maxOrNull() ?: return false
        return boundary in remoteNumbers
    }

    fun nextNumber(
        reference: List<ChapterIdentity.Key>,
        replacement: List<ChapterIdentity.Key>,
        after: Double,
        before: Double?,
    ): Int? {
        if (!after.isFinite() || after < 1.0 || after >= 9999.0 || after != after.toInt().toDouble()) return null
        if (before != null && (!before.isFinite() || before <= after + 1.0)) return null
        val boundary = after.toInt()
        val local = wholeNumbers(reference)
        val remote = wholeNumbers(replacement)
        return (boundary + 1).takeIf { boundary in local && boundary in remote && it in remote }
    }
}
