package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test

// KMK -->
class RadarCardResultsTest {
    private fun card(id: Long, path: String, lead: Int = 2) =
        RadarMatch(7, id, "Source $id", "Series", 3.0, 3.0 + lead, lead, 1000, path, "Series")

    @Test
    fun `a delayed panel can add a better result without erasing other sources`() {
        val first = card(1, "/one")
        val better = card(2, "/two", 3)
        for ((catalogue, panel) in listOf(first to better, better to first)) {
            val result = RadarCardResults(catalogue, null).withPanel(panel, null)
            check(result.match?.sourceId == 2L && result.review == null)
            check(result.match?.alternatives?.map { it.sourceId } == listOf(2L, 1L))
        }
    }

    @Test
    fun `an older snapshot cannot replace the current chapters`() {
        val first = card(1, "/one")
        val original = RadarCardResults(first, null)
        check(original.withPanel(first.copy(mangaId = 2), null) == original)
        check(original.withPanel(first.copy(currentMaxChapter = 5.0), null) == original)
        check(original.withPanel(null, null) == original)
        check(original.withPanel(first, null).match?.alternatives?.size == 1)
    }

    @Test
    fun `two live links from the same site are never actionable`() {
        val first = card(1, "/one")
        val conflict = RadarCardResults(first, null).withPanel(card(1, "/other", 3), null)
        check(conflict.match == null)
        val warning = checkNotNull(conflict.review)
        check(warning.reason == RadarReviewReason.MULTIPLE_LINKS)
        check(warning.candidate.alternatives.map { it.remoteUrl }.toSet() == setOf("/one", "/other"))
        check(warning.candidate.alternatives.all { it.aheadBy == 0 && it.coveredMissingChapters.isEmpty() })
        check(RadarCardResults(first, null).withPanel(null, warning).match == null)
        val separate = RadarCardResults(card(2, "/else"), null).withPanel(null, warning)
        check(separate.match?.sourceId == 2L && separate.review == warning)
    }

    @Test
    fun `a replacement without new chapters never hides the one confirmed continuation or gap`() {
        val old = card(1, "/outdated", 0)
        val next = card(1, "/next")
        val gap = card(1, "/patch", 0).copy(coveredMissingChapters = listOf(2))
        for (hit in listOf(next, gap)) {
            for ((catalogue, panel) in listOf(old to hit, hit to old)) {
                val result = RadarCardResults(catalogue, null).withPanel(panel, null)
                check(result.match?.remoteUrl == hit.remoteUrl && result.review == null)
                check(result.match?.alternatives?.size == 1)
            }
        }
        val tied = RadarCardResults(old, null).withPanel(card(1, "/equal", 0), null)
        check(tied.match == null && tied.review?.reason == RadarReviewReason.MULTIPLE_LINKS)
    }

    @Test
    fun `overflow blocks only the unresolved source`() {
        val first = card(1, "/one")
        val catalogue = RadarCardResults(first, null).withPanel(card(2, "/else"), null)
        val filtered = catalogue.withPanel(null, null, overflowSource = 1)
        check(filtered.match?.sourceId == 2L && filtered.match.alternatives.size == 1)
        check(RadarCardResults(first, null).withPanel(null, null, overflowSource = 1).match == null)
    }
}
// KMK <--
