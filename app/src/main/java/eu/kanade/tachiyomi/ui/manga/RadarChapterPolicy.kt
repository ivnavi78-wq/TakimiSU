package eu.kanade.tachiyomi.ui.manga

import tachiyomi.domain.chapter.service.ChapterCoverage
import tachiyomi.domain.chapter.service.ChapterIdentity

/** Numeric continuation is conservative: scoped, split and fractional series need a scoped UI. */
internal object RadarChapterPolicy {
    fun wholeNumbers(keys: List<ChapterIdentity.Key>): Set<Int> {
        if (keys.any {
                it.season != null || it.volume != null ||
                    it.kind !in setOf(ChapterIdentity.Kind.WHOLE, ChapterIdentity.Kind.EXTRA)
            }
        ) return emptySet()
        return ChapterCoverage.unscopedWholeNumbers(keys)
    }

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
