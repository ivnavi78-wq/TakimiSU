package eu.kanade.tachiyomi.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

// KMK -->
class ReaderTimerTest {
    @Test
    fun `deadline survives delayed callback and sleep without an early zero`() {
        val timer = ReaderTimer.Minutes(deadlineMs = 62_000L, seconds = 60)
        assertEquals(timer, timer.at(2_003L))
        assertEquals(timer.copy(seconds = 11), timer.at(51_132L))
        assertEquals(timer.copy(seconds = 1), timer.at(61_999L))
        assertEquals(ReaderTimer.Expired, timer.at(62_000L))
        assertEquals(ReaderTimer.Expired, timer.at(160_000L))
    }

    @Test
    fun `chapter timer ignores initial bind and recreation then expires at the chosen count`() {
        val timer = ReaderTimer.Chapters(2, null)
        val first = ReaderTimer.Chapters(2, 15L)
        assertEquals(first, timer.entered(15L))
        assertEquals(first, first.entered(-1L))
        assertEquals(first, first.entered(15L))
        val second = ReaderTimer.Chapters(1, 17L)
        assertEquals(second, first.entered(17L))
        assertEquals(ReaderTimer.Expired, second.entered(25L))
    }

    @Test
    fun `invalid intervals disable scheduled turns and a positive interval always suspends`() {
        for (seconds in listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY, 10000f)) assertNull(intervalMillis(seconds))
        assertEquals(1L, intervalMillis(0.00001f))
        assertEquals(1500L, intervalMillis(1.5f))
    }

    @Test
    fun `duplicate slots do not trap the reader at one speed`() {
        assertEquals(3.2f, nextReaderSpeed(1f, listOf(1f, 1f, 3.2f)))
        assertEquals(1f, nextReaderSpeed(3f, listOf(1f, 1.8f, 3.2f)))
        assertEquals(1f, nextReaderSpeed(1f, listOf(1f, 1f, 1f)))
    }
}
// KMK <--
