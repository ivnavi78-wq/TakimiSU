package eu.kanade.tachiyomi.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.TakimiTitleEngine as SharedTitleEngine

class TakimiTitleEngineTest {
    @Test
    fun `indexed alias matching preserves pairwise precedence and facade results`() {
        val titles = listOf(
            "", "!!!", "The King of Soloplay", "The King of Solo Play", "Ёлка",
            "елка", "ＡＢＣ", "abc", "title 2", "title 3", "one two", "onetwo", "İ",
        )
        val samples = listOf(emptyList(), titles, titles.reversed()) + titles.map { listOf(it) }
        for (left in samples) {
            for (right in samples) {
                val expected = left.flatMap { a -> right.map { b -> SharedTitleEngine.compare(a, b) } }
                    .maxByOrNull { it.ordinal } ?: SharedTitleEngine.Match.NONE
                assertEquals(expected, SharedTitleEngine.bestMatch(left, right))
                assertEquals(expected.name, TakimiTitleEngine.bestMatch(left, right).name)
            }
        }
    }

    @Test
    fun `normalization facade preserves shared Unicode and compact keys`() {
        for (title in listOf("Ёлка", "ＡＢＣ", "The King of Solo Play", "卷 ２", "İ", "!!!")) {
            assertEquals(SharedTitleEngine.normalize(title), TakimiTitleEngine.normalize(title))
            assertEquals(SharedTitleEngine.compact(title), TakimiTitleEngine.compact(title))
        }
        assertEquals(TakimiTitleEngine.Match.COMPACT, TakimiTitleEngine.compare("Solo Play", "Soloplay"))
        assertEquals(TakimiTitleEngine.Match.NONE, TakimiTitleEngine.compare("ab c", "abc"))
    }

    @Test
    fun `fuzzy edit distance keeps score and numbered edition conflict`() {
        assertEquals(0.8 * (1.0 - 1.0 / 6.0), SharedTitleEngine.similarity("abcdef", "abcdeg").score, 1e-12)
        assertEquals(0.0, SharedTitleEngine.similarity("Title 2", "Title 3").score)
        assertEquals(true, SharedTitleEngine.similarity("Title 2", "Title 3").conflictingNumbers)
    }
}
