package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class ReaderMotionTest {
    @Test
    fun `zoom and translation map the reading strip into the actual page`() {
        assertEquals(260f, contentY(420f, 400f, 500f, 2f))
        assertEquals(1160f, contentY(580f, -500f, 1000f, 0.5f))
        val narrowCaption = FloatArray(100) { if (it == 49) 0.8f else 0f }
        assertEquals(0.8f, TextDensity.inStrip(narrowCaption, 0.42f, 0.58f))
        assertEquals(0.8f, TextDensity.inStrip(narrowCaption, -1f, 2f))
        assertEquals(0f, TextDensity.inStrip(narrowCaption, 0.5f, 1.1f))
        assertEquals(0f, TextDensity.inStrip(FloatArray(0), 0f, 1f))
    }

    @Test
    fun `speed follows elapsed time at 24 to 144 Hz and never catches up a long touch`() {
        for (hz in listOf(24, 30, 60, 90, 120, 144)) {
            val motion = ReaderMotion()
            val pixels = (0..hz).sumOf { motion.advance(it * 1_000_000_000L / hz, 183f) }
            assertTrue(pixels in 182..183)
            motion.pause()
            assertEquals(0, motion.advance(10_000_000_000L, 183f))
            assertTrue(motion.advance(20_000_000_000L, 183f) <= 10)
        }
    }

    @Test
    fun `three cruise strengths slow down and then smoothly regain full speed`() {
        for ((strength, target) in listOf(0.70f, 0.52f, 0.38f).withIndex()) {
            val motion = ReaderMotion()
            motion.setTarget(0L, TextDensity.multiplier(1f, strength))
            for (i in 0..120) motion.advance(i * 16_666_667L, 120f)
            assertEquals(target, motion.multiplier, 0.002f)
            motion.setTarget(2_000_000_000L, TextDensity.multiplier(0f, strength))
            motion.advance(121 * 16_666_667L, 120f)
            assertTrue(motion.multiplier > target && motion.multiplier < 1f)
            for (i in 122..300) motion.advance(i * 16_666_667L, 120f)
            assertEquals(1f, motion.multiplier)
        }
    }

    @Test
    fun `small repeated strokes in a long strip survive sampling without reacting to flat art or colored signs`() {
        fun detect(ink: Int, background: Int, vertical: Boolean = false): FloatArray {
            return TextDensity.profile(360, 8000) { y, row ->
                row.fill(background)
                if (vertical || y in 3950..4050) {
                    for (x in 80 until 280) {
                        if (x % 7 < 2 && (vertical || (y + x / 7) % 10 < 6)) row[x] = ink
                    }
                }
            }
        }

        for ((ink, background) in listOf(0 to 0xffffff, 0xffffff to 0, 0 to 0xffe593)) {
            val profile = detect(ink, background)
            assertTrue(TextDensity.inStrip(profile, 0.48f, 0.52f) > 0.4f)
            assertEquals(0f, TextDensity.inStrip(profile, 0.6f, 0.72f))
        }
        assertEquals(0f, detect(0, 0xffffff, vertical = true).max())
        assertEquals(0f, detect(0xff0000, 0xffffff).max())
        assertEquals(0f, detect(0xffffff, 0xffffff).max())
    }
}
// KMK <--
