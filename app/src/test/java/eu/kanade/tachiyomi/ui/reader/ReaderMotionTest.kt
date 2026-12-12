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

    @Test
    fun `ink tinted by the paper survives a band boundary but isolated coloured marks do not`() {
        fun caption(background: Int, ink: Int, shift: Boolean): Float {
            val profile = TextDensity.profile(360, 8000) { y, row ->
                row.fill(background)
                if (y in 3996..4003) {
                    val offset = if (y % 4 == 0) {
                        0
                    } else if (shift) {
                        3
                    } else {
                        return@profile
                    }
                    for (x in 72 until 288) {
                        if ((x + offset) % 8 < 2) row[x] = ink
                    }
                }
            }
            return TextDensity.inStrip(profile, 0.49f, 0.51f)
        }
        assertTrue(caption(0xffdf90, 0x695010, true) > 0.18f)
        assertEquals(0f, caption(0xffffff, 0x695010, true))
        assertEquals(0f, caption(0xffffff, 0, false))
    }

    @Test
    fun `diagonal lines do not trigger cruise or mask dialogue between them`() {
        fun density(caption: Boolean): Float {
            val profile = TextDensity.profile(360, 8000) { y, row ->
                for (x in row.indices) {
                    val hatching = x !in 80..279 && (x + y / 2) % 7 < 2
                    val letters = caption && x in 110..250 && y in 3996..4007 &&
                        (x + if (y % 4 == 0) 0 else 3) % 8 < 2
                    row[x] = if (hatching || letters) 0 else 0xffffff
                }
            }
            return TextDensity.inStrip(profile, 0.48f, 0.52f)
        }
        assertEquals(0f, density(false))
        assertTrue(density(true) > 0.18f)
    }
}
// KMK <--
