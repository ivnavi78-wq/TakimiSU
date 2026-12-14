package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.service.ChapterIdentity

class RadarChapterPolicyTest {
    private fun key(name: String, number: Double) = ChapterIdentity.identify(name, number)
    private fun whole(vararg numbers: Int) = numbers.map { key("Chapter $it", it.toDouble()) }

    // KMK -->
    private fun series(keys: List<ChapterIdentity.Key>) = RadarChapterPolicy.Series(keys)

    @Test
    fun `a default volume on either side and old fractions do not erase a four chapter lead`() {
        val local = (1..253).map { key("Том 1 Глава $it", it.toDouble()) }
        val remote = (257 downTo 1).map { key("Глава $it", it.toDouble()) } +
            key("Глава 93.5", 93.5) + key("Пролог", -1.0) + key("Бонус 302", 302.0)
        val lead = series(local).continuationIn(series(remote))
        check(lead.count == 4 && lead.review == null)
        check(series(whole(252, 253)).continuationIn(series(local + key("Том 1 Глава 254", 254.0))).count == 1)
        check(!RadarChapterPolicy.coversBoundary(local, remote))
        check(RadarChapterPolicy.nextNumber(local, remote, 253.0, null) == null)
    }

    @Test
    fun `a high maximum alone only offers a manual check and never skips the first missing number`() {
        val local = series(whole(252, 253))
        val gap = local.continuationIn(series(whole(253, 255, 256, 257)))
        check(gap.count == 0 && gap.review == RadarReviewReason.MISSING_NEXT)
        val missing = local.continuationIn(series(whole(254, 255, 256, 257)))
        check(missing.count == 0 && missing.review == RadarReviewReason.MISSING_BOUNDARY)
        check(local.continuationIn(series(whole(253, 254, 254, 257))).count == 1)
        check(local.continuationIn(series(whole(250, 253))).review == null)
    }

    @Test
    fun `only unambiguous whole numbers count even when there are unrelated parts`() {
        val local = series(whole(252, 253) + key("Chapter 12 Part 1", 12.0))
        val remote = whole(252, 253, 254, 255, 256)
        check(local.continuationIn(series(remote + key("Chapter 255 Part 1", 255.0))).count == 1)
        check(local.continuationIn(series(remote + key("Chapter 254", 4.0))).count == 0)
        check(local.continuationIn(series(whole(253, 255) + key("Chapter 254.5", 254.5))).count == 0)
        check(series(whole(253) + key("Chapter 253.5", 253.5)).continuationIn(series(remote)).count == 0)
        check(series(whole(253) + key("Chapter 254 Part 1", 254.0)).continuationIn(series(remote)).count == 0)
    }

    @Test
    fun `reset numbering and insufficient overlap cannot be flattened`() {
        val local = series(whole(252, 253))
        for (label in listOf("Season 1", "Volume 2", "Season 2 Volume 1")) {
            val scoped = (252..257).map { key("$label Chapter $it", it.toDouble()) }
            check(local.continuationIn(series(scoped)).review == RadarReviewReason.NUMBERING)
            check(local.continuationIn(series(scoped + whole(1))).count == 0)
        }
        val volume = (253..257).map { key("Том 1 Глава $it", it.toDouble()) }
        check(local.continuationIn(series(volume)).count == 0)
        check(local.continuationIn(series(volume + key("Том 2 Глава 1", 1.0))).count == 0)
        check(series(volume.take(2)).continuationIn(series(volume)).count == 3)
    }

    @Test
    fun `only a uniform default volume is safe for a numeric bridge`() {
        val volume = (252..257).map { key("Том 1 Глава $it", it.toDouble()) }
        check(RadarChapterPolicy.supportsNumericRange(volume))
        check(RadarChapterPolicy.isNumericChapter(volume[2], 254.0, allowDefaultVolume = true))
        check(!RadarChapterPolicy.isNumericChapter(volume[2], 254.0))
        check(!RadarChapterPolicy.supportsNumericRange(volume + whole(1)))
        check(!RadarChapterPolicy.supportsNumericRange(volume + key("Том 2 Глава 1", 1.0)))
        check(!RadarChapterPolicy.supportsNumericRange(volume + key("Том 1 Глава 258 Часть 1", 258.0)))
    }
    // KMK <--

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
