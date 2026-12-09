package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RadarCachePolicyTest {
    @Test
    fun `freshness rejects future expired and malformed timestamps`() {
        assertTrue(RadarCachePolicy.isFresh(100, 100, 0))
        assertTrue(RadarCachePolicy.isFresh(100, 200, 100))
        assertFalse(RadarCachePolicy.isFresh(100, 201, 100))
        assertFalse(RadarCachePolicy.isFresh(101, 100, 100))
        assertFalse(RadarCachePolicy.isFresh(Long.MIN_VALUE, Long.MAX_VALUE, 100))
        assertFalse(RadarCachePolicy.isFresh(100, 100, -1))
    }

    @Test
    fun `negative cache requires successful completion of the selected candidates`() {
        assertTrue(RadarCachePolicy.canCacheNegative(3, 3, 0, 0))
        assertFalse(RadarCachePolicy.canCacheNegative(0, 0, 0, 0))
        assertFalse(RadarCachePolicy.canCacheNegative(2, 3, 0, 0))
        assertFalse(RadarCachePolicy.canCacheNegative(3, 3, 1, 0))
        assertFalse(RadarCachePolicy.canCacheNegative(3, 3, 0, 1))
    }
}
