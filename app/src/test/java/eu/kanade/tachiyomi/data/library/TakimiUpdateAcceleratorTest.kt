package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.SourceRequestPriority
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

class TakimiUpdateAcceleratorTest {
    // KMK -->
    @Test
    fun `only manual single-source tail uses shorter spacing and still yields to the reader and backoff`() {
        val normal = SourceRequestPriority.BACKGROUND
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(automatic = true, remainingSources = 1, throttled = false))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(automatic = false, remainingSources = 2, throttled = false))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(automatic = false, remainingSources = 1, throttled = true))

        val tail = SourceRequestPriority.forLibraryUpdate(automatic = false, remainingSources = 1, throttled = false)
        assertTrue(tail.yieldsToReader)
        assertEquals(SourceRequestPriority.USER_ACTION.baseDelayMs, tail.baseDelayWithBackoff(0))
        assertEquals(normal.baseDelayMs, tail.baseDelayWithBackoff(500))
    }

    @Test
    fun `large manual sources can use spare capacity after healthy responses only`() {
        assertTrue(TakimiUpdateAccelerator.isLargeManualQueue(false, 880, 1805))
        assertFalse(TakimiUpdateAccelerator.isLargeManualQueue(true, 880, 1805))
        assertFalse(TakimiUpdateAccelerator.isLargeManualQueue(false, 404, 1805))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 8, true, true))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 7, false, true))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 8, false, false))
        assertTrue(TakimiUpdateAccelerator.canAddTailWorker(4, 8, false, true))
        assertEquals(SourceRequestPriority.MANUAL_LIBRARY_TAIL, SourceRequestPriority.forLibraryUpdate(false, 4, false, true))
        assertEquals(SourceRequestPriority.BACKGROUND, SourceRequestPriority.forLibraryUpdate(true, 4, false, true))
        assertEquals(SourceRequestPriority.BACKGROUND, SourceRequestPriority.forLibraryUpdate(false, 4, true, true))
    }
    // KMK <--

    @Test
    fun `manual refresh does not inherit automatic reading and release restrictions`() {
        val configured = setOf("manga_fully_read", "manga_ongoing", "manga_started", "manga_outside_release_period")
        assertEquals(emptySet<String>(), TakimiUpdateAccelerator.activeSmartRestrictions(false, configured))
        assertEquals(configured, TakimiUpdateAccelerator.activeSmartRestrictions(true, configured))
    }

    @Test
    fun `numeric title identifiers are not source failures`() {
        for (message in listOf("Failed to parse item 429", "Invalid title 502", "Missing manga 500")) {
            val error = IllegalStateException(message)
            assertFalse(TakimiUpdateAccelerator.isRateLimitOrCloudflareError(error, message))
            assertFalse(TakimiUpdateAccelerator.isCircuitBreakerTrippableError(error, message))
        }
    }

    @Test
    fun `explicit rate limits and genuine transport failures remain evidence`() {
        for (error in listOf(IOException("HTTP 429"), IOException("HTTP 503"), SocketTimeoutException("timeout"))) {
            assertTrue(TakimiUpdateAccelerator.isCircuitBreakerTrippableError(error, error.message))
        }
        for (message in listOf("HTTP 403", "HTTP 401", "HTTP 404", "HTTP 451", "Login required")) {
            assertFalse(TakimiUpdateAccelerator.isCircuitBreakerTrippableError(IOException(message), message))
        }
    }
}
