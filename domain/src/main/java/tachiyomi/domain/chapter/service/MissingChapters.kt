package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import kotlin.math.floor

/** Inclusive integer range. Fractional chapters cannot be inferred from numbering alone. */
data class MissingChapterRange(val first: Int, val last: Int) {
    val count: Int get() = last - first + 1
}

private fun chapterBase(number: Double): Int? =
    number.takeIf { it.isFinite() && it >= 0.0 && it < Int.MAX_VALUE.toDouble() }
        ?.let { floor(it).toInt() }

/** Detect gaps without allocating a list containing every missing chapter. */
fun List<Double>.missingChapterRanges(includeLeading: Boolean = true): List<MissingChapterRange> {
    val numbers = mapNotNull(::chapterBase).distinct().sorted()
    if (numbers.isEmpty()) return emptyList()
    var previous = if (includeLeading) 0 else numbers.first()
    return buildList {
        for (number in numbers) {
            if (number > previous + 1) add(MissingChapterRange(previous + 1, number - 1))
            previous = number
        }
    }
}

fun List<Double>.missingChaptersCount(): Int = missingChapterRanges().sumOf { it.count }

fun calculateChapterGap(higherChapter: Chapter?, lowerChapter: Chapter?): Int {
    if (higherChapter == null || lowerChapter == null) return 0
    if (!higherChapter.isRecognizedNumber || !lowerChapter.isRecognizedNumber) return 0
    return calculateChapterGap(higherChapter.chapterNumber, lowerChapter.chapterNumber)
}

fun calculateChapterGap(higherChapterNumber: Double, lowerChapterNumber: Double): Int {
    val higher = chapterBase(higherChapterNumber) ?: return 0
    val lower = chapterBase(lowerChapterNumber) ?: return 0
    return (higher - lower - 1).coerceAtLeast(0)
}
