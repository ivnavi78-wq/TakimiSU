package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class WebtoonPageBoundsTest {
    @Test
    fun tallPageAtExactStartWinsOverItsCachedPredecessor() {
        assertTrue(isWebtoonPageCandidate(0, 3600, 0, 2464))
        assertFalse(isWebtoonPageCandidate(-3600, 0, 0, 2464))
        assertTrue(isWebtoonPageCandidate(32, 3632, 32, 2496))
        assertFalse(isWebtoonPageCandidate(-3568, 32, 32, 2496))
        assertTrue(isWebtoonPageCandidate(31, 3631, 32, 2496))
        assertFalse(isWebtoonPageCandidate(33, 3633, 32, 2496))
    }

    @Test
    fun onlyVisibleEndsOrFullViewportCoverageCount() {
        assertTrue(isWebtoonPageCandidate(-90, 1, 0, 100))
        assertTrue(isWebtoonPageCandidate(50, 100, 0, 100))
        assertTrue(isWebtoonPageCandidate(0, 100, 0, 100))
        assertFalse(isWebtoonPageCandidate(-90, -1, 0, 100))
        assertFalse(isWebtoonPageCandidate(100, 200, 0, 100))
        assertFalse(isWebtoonPageCandidate(20, 20, 0, 100))
        assertFalse(isWebtoonPageCandidate(0, 100, 0, 0))
    }
}
// KMK <--
