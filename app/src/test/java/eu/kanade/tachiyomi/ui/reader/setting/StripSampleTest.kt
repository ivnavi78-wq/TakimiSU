package eu.kanade.tachiyomi.ui.reader.setting

// KMK -->
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StripSampleTest {
    @Test
    fun `ordinary pages small banners invalid bounds and overflow never imply a strip`() {
        for ((w, h) in listOf(720 to 720, 800 to 1200, 1200 to 800, 319 to 3600, 0 to 1000, Int.MAX_VALUE to Int.MAX_VALUE)) {
            assertEquals(StripShape.ORDINARY, StripShape.from(w, h))
        }
        assertEquals(StripShape.TALL, StripShape.from(800, 1600))
        assertEquals(StripShape.STRIP, StripShape.from(720, 3600))
    }

    @Test
    fun `a tall first page or cover followed by a strip can open without tags`() {
        val single = StripSample(0)
        single.record(0, StripShape.STRIP)
        assertTrue(single.matches(0))
        val cover = StripSample(0)
        cover.record(1, StripShape.STRIP)
        assertFalse(cover.matches(0))
        cover.record(0, StripShape.ORDINARY)
        assertTrue(cover.matches(0))
    }

    @Test
    fun `moderate ratios require independent neighbours even if loaded out of order`() {
        val sample = StripSample(82)
        sample.record(82, StripShape.TALL)
        assertFalse(sample.needs(82))
        sample.record(82, StripShape.TALL)
        sample.record(84, StripShape.TALL)
        assertFalse(sample.matches(82))
        sample.record(81, StripShape.TALL)
        assertTrue(sample.matches(82))
        assertFalse(sample.matches(84))
    }

    @Test
    fun `a late illustration or a neighbouring chapter cannot change the opening window`() {
        val sample = StripSample(0)
        sample.record(1, StripShape.ORDINARY)
        sample.record(2, StripShape.STRIP)
        sample.record(5, StripShape.STRIP)
        assertFalse(sample.matches(1))
        assertFalse(sample.matches(5))
        assertFalse(StripSample(0).matches(2))
    }
}
// KMK <--
