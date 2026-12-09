package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.service.ChapterIdentity

class RadarChapterPolicyTest {
    private fun key(name: String, number: Double) = ChapterIdentity.identify(name, number)
    private fun whole(vararg numbers: Int) = numbers.map { key("Chapter $it", it.toDouble()) }

    @Test
    fun `row count and extras never manufacture chapter maximum`() {
        check(RadarChapterPolicy.maximum(List(100) { key("Chapter 3", 3.0) }) == 3.0)
        check(RadarChapterPolicy.maximum(List(100) { key("Unknown", -1.0) }) == null)
        check(RadarChapterPolicy.maximum(whole(1, 2) + key("Bonus 99", 99.0)) == 2.0)
    }

    @Test
    fun `season and volume resets are not an unscoped series`() {
        val seasons = listOf(key("Season 1 Chapter 1", 1.0), key("Season 2 Chapter 1", 1.0))
        val volumes = listOf(key("Volume 1 Chapter 1", 1.0), key("Volume 2 Chapter 1", 1.0))
        check(RadarChapterPolicy.wholeNumbers(seasons).isEmpty())
        check(RadarChapterPolicy.wholeNumbers(volumes).isEmpty())
        check(!RadarChapterPolicy.coversBoundary(seasons, whole(1, 2)))
    }

    @Test
    fun `fractions and split chapters cannot masquerade as whole numeric continuation`() {
        val fraction = whole(1, 2) + key("Chapter 2.5", 2.5)
        val split = whole(1) + listOf(key("Chapter 2 Part 1 of 2", 2.0), key("Chapter 2 Part 2 of 2", 2.1))
        check(RadarChapterPolicy.maximum(fraction) == 2.5)
        check(RadarChapterPolicy.wholeNumbers(fraction).isEmpty())
        check(RadarChapterPolicy.wholeNumbers(split).isEmpty())
        check(!RadarChapterPolicy.coversBoundary(whole(1, 2), split))
    }

    @Test
    fun `replacement must contain boundary and immediate next chapter in requested interval`() {
        check(RadarChapterPolicy.coversBoundary(whole(1, 2), whole(2, 3)))
        check(!RadarChapterPolicy.coversBoundary(whole(1, 2), whole(3, 4, 100)))
        check(RadarChapterPolicy.nextNumber(whole(1, 2), whole(2, 3, 5), 2.0, null) == 3)
        check(RadarChapterPolicy.nextNumber(whole(1, 2), whole(2, 4, 5), 2.0, null) == null)
        check(RadarChapterPolicy.nextNumber(whole(1, 2), whole(2, 3, 5), 2.0, 3.0) == null)
    }

    @Test
    fun `invalid boundaries and unknown chapter identities fail closed`() {
        val local = whole(1, 2)
        val remote = whole(2, 3)
        for (boundary in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, 2.5, 9999.0)) {
            check(RadarChapterPolicy.nextNumber(local, remote, boundary, null) == null)
        }
        check(RadarChapterPolicy.wholeNumbers(remote + key("Chapter 9", 3.0)).isEmpty())
    }

    @Test
    fun `manual numeric range allows exact fractional chapters but not scoped or split identities`() {
        val fraction = key("Chapter 2.5", 2.5)
        val extra = key("Bonus 99", 99.0)
        check(RadarChapterPolicy.supportsNumericRange(whole(1, 2) + fraction + extra))
        check(RadarChapterPolicy.isNumericChapter(fraction, 2.5))
        check(!RadarChapterPolicy.isNumericChapter(fraction, 2.0))
        check(!RadarChapterPolicy.isNumericChapter(extra, 99.0))
        check(!RadarChapterPolicy.supportsNumericRange(whole(1, 2) + key("Season 2 Chapter 1", 1.0)))
        check(!RadarChapterPolicy.supportsNumericRange(whole(1, 2) + key("Chapter 3 Part 1 of 2", 3.0)))
    }
}
