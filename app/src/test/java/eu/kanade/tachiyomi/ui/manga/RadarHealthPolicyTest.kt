package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.network.SourceRateLimiter
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

class RadarHealthPolicyTest {
    @Test
    fun `wrapped title errors do not count as source outages`() {
        for (message in listOf("HTTP 403", "HTTP 404", "HTTP 410", "HTTP 451", "No chapters", "Source not installed", "Login required")) {
            assertFalse(RadarHealthPolicy.shouldRecord(IOException("wrapper", IOException(message))), message)
        }
    }

    @Test
    fun `wrapped cancellation and both cooldown forms are excluded`() {
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("wrapper", CancellationException("cancelled"))))
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("wrapper", SourceRateLimiter.SourceCooldownException(1L, 1000L))))
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("wrapper", IOException("Source is cooling down"))))
    }

    @Test
    fun `real protection failures and network timeout remain evidence`() {
        assertTrue(RadarHealthPolicy.shouldRecord(IOException("wrapper", IOException("HTTP 429"))))
        assertTrue(RadarHealthPolicy.shouldRecord(IOException("Cloudflare challenge failed")))
        assertTrue(RadarHealthPolicy.shouldRecord(SocketTimeoutException("Radar source timeout")))
        assertTrue(RadarHealthPolicy.shouldRecord(null, 503))
        assertFalse(RadarHealthPolicy.shouldRecord(null, 401))
        assertFalse(RadarHealthPolicy.shouldRecord(null, 404))
        assertFalse(RadarHealthPolicy.shouldRecord(null, 403))
    }

    @Test
    fun `failure streak expires after a day or a reversed clock`() {
        val start = 1000L
        val initial = RadarFailureStreak(1, start)
        assertEquals(2, initial.next(start + 100L).count)
        assertEquals(2, initial.next(start + RadarHealthPolicy.FAILURE_WINDOW_MS - 1).count)
        assertEquals(1, initial.next(start + RadarHealthPolicy.FAILURE_WINDOW_MS).count)
        assertEquals(1, initial.next(start - 1).count)
        assertEquals(1000, RadarFailureStreak(1000, start).next(start + 1).count)
    }

    @Test
    fun `future or invalid persistent timestamps do not increase a failure streak`() {
        assertFalse(RadarHealthPolicy.isRecent(1001L, 1000L))
        assertFalse(RadarHealthPolicy.isRecent(-1L, 1000L))
        assertFalse(RadarHealthPolicy.isRecent(1L, 1L + RadarHealthPolicy.FAILURE_WINDOW_MS))
        assertTrue(RadarHealthPolicy.isRecent(1000L, 1000L))
    }
}
