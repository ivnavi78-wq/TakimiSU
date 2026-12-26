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
    fun `a modern ReManga queue is serial in auto without rewriting explicit choices or other sources`() {
        val remanga = TakimiUpdateAccelerator.REMANGA_CLASS
        val kei = "keiyoushi.source.KeiSource"
        assertEquals(1, TakimiUpdateAccelerator.sourceWorkers(0, remanga, kei))
        assertEquals(2, TakimiUpdateAccelerator.sourceWorkers(0, remanga, "HttpSource"))
        assertEquals(2, TakimiUpdateAccelerator.sourceWorkers(0, "Other", kei))
        for (fixed in 1..4) assertEquals(fixed, TakimiUpdateAccelerator.sourceWorkers(fixed, remanga, kei))
    }
    // KMK <--

    // KMK -->
    @Test
    fun `ordinary automatic queues retain background spacing and manual tail still yields`() {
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
    fun `automatic pacing only accelerates the last large healthy queue and respects backoff`() {
        for (remaining in 1..8) {
            for (throttled in listOf(true, false)) {
                for (ready in listOf(true, false)) {
                    val priority = SourceRequestPriority.forLibraryUpdate(true, remaining, throttled, ready)
                    val fast = remaining == 1 && ready && !throttled
                    assertTrue(priority.yieldsToReader)
                    assertEquals(if (fast) 200L else 650L, priority.baseDelayWithBackoff(0))
                    assertEquals(650L, priority.baseDelayWithBackoff(500))
                }
            }
        }
        assertFalse(TakimiUpdateAccelerator.isLargeQueue(36, 1789))
    }

    @Test
    fun `a throttled second queue cannot hold the healthy automatic tail at background pace`() {
        val fast = SourceRequestPriority.LIBRARY_TAIL
        val normal = SourceRequestPriority.BACKGROUND
        val ready = TakimiUpdateAccelerator.isLargeQueue(877, 1789) &&
            TakimiUpdateAccelerator.canAddTailWorker(2, 8, false)
        assertEquals(fast, SourceRequestPriority.forLibraryUpdate(true, 2, false, ready, throttledPeer = true))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(true, 2, false, ready, throttledPeer = false))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(true, 2, true, ready, throttledPeer = true))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(true, 3, false, ready, throttledPeer = true))
        assertEquals(normal, SourceRequestPriority.forLibraryUpdate(true, 2, false, false, throttledPeer = true))
    }

    @Test
    fun `large queues use spare capacity after healthy responses without accelerating background requests`() {
        assertTrue(TakimiUpdateAccelerator.isLargeQueue(875, 1791))
        assertTrue(TakimiUpdateAccelerator.isLargeQueue(880, 1805))
        assertTrue(TakimiUpdateAccelerator.isLargeQueue(877, 1789))
        assertFalse(TakimiUpdateAccelerator.isLargeQueue(404, 1805))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 8, true, true))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 7, false, true))
        assertFalse(TakimiUpdateAccelerator.canAddTailWorker(4, 8, false, false))
        assertTrue(TakimiUpdateAccelerator.canAddTailWorker(4, 8, false, true))
        assertEquals(SourceRequestPriority.LIBRARY_TAIL, SourceRequestPriority.forLibraryUpdate(false, 4, false, true))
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
        // KMK -->
        val moved = java.net.SocketException("Old API/URL")
        assertFalse(TakimiUpdateAccelerator.isCircuitBreakerTrippableError(moved, moved.message))
        // KMK <--
        for (message in listOf("HTTP 403", "HTTP 401", "HTTP 404", "HTTP 451", "Login required")) {
            assertFalse(TakimiUpdateAccelerator.isCircuitBreakerTrippableError(IOException(message), message))
        }
    }
}
