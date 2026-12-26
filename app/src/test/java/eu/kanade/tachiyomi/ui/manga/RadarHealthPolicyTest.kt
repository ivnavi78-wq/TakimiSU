package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.network.SourceRateLimiter
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RadarHealthPolicyTest {
    // KMK -->
    @Test
    fun `time spent on a paginated title does not put Radar on cooldown`() {
        val limit = eu.kanade.tachiyomi.data.library.LibraryFetchDeadline()
        assertFalse(RadarHealthPolicy.shouldRecord(limit))
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("wrapped", limit)))
        assertTrue(RadarHealthPolicy.shouldRecord(SocketTimeoutException()))
    }

    @Test
    fun `a missing page with a login hint never penalizes the source`() {
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("HTTP 404. Необходима авторизация через WebView")))
        assertFalse(RadarHealthPolicy.shouldRecord(IOException("HTTP 404", IOException("Please sign in"))))
    }
    // KMK <--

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
    fun `failure streak expires after two minutes or a reversed clock`() {
        val start = 1000L
        val initial = RadarFailureStreak(1, start)
        assertEquals(2, initial.next(start + 100L).count)
        assertEquals(2, initial.next(start + RadarHealthPolicy.STREAK_WINDOW_MS - 1).count)
        assertEquals(1, initial.next(start + RadarHealthPolicy.STREAK_WINDOW_MS).count)
        assertEquals(1, initial.next(start - 1).count)
        assertEquals(1000, RadarFailureStreak(1000, start).next(start + 1).count)
    }

    @Test
    fun `unknown parsing errors do not pause a source and local pauses are bounded`() {
        assertFalse(RadarHealthPolicy.shouldRecord(IllegalStateException("Failed to parse title 502")))
        assertEquals(0L, RadarHealthPolicy.pauseMillis(false, false, 2))
        assertEquals(120_000L, RadarHealthPolicy.pauseMillis(false, false, 3))
        assertEquals(60_000L, RadarHealthPolicy.pauseMillis(true, false, 10))
        assertEquals(900_000L, RadarHealthPolicy.pauseMillis(false, true, 10))
        assertEquals(121_000L, RadarHealthPolicy.boundedDeadline(1_000L, 7_201_000L, "Таймаут ответа"))
        assertEquals(61_000L, RadarHealthPolicy.boundedDeadline(1_000L, 7_201_000L, "HTTP 429 (лимит запросов)"))
        assertEquals(901_000L, RadarHealthPolicy.boundedDeadline(1_000L, 7_201_000L, "HTTP 403 (доступ запрещён)"))
        assertEquals(2_000L, RadarHealthPolicy.boundedDeadline(1_000L, 2_000L, "Таймаут ответа"))
    }

    @Test
    fun `future or invalid persistent timestamps do not increase a failure streak`() {
        assertFalse(RadarHealthPolicy.isRecent(1001L, 1000L))
        assertFalse(RadarHealthPolicy.isRecent(-1L, 1000L))
        assertFalse(RadarHealthPolicy.isRecent(1L, 1L + RadarHealthPolicy.FAILURE_WINDOW_MS))
        assertTrue(RadarHealthPolicy.isRecent(1000L, 1000L))
    }

    // KMK -->
    @Test
    fun `future cooldown does not block a batch after a clock rollback`() {
        val entry = SourceHealthEntry(1L, "fixture", cooldownUntilMillis = 3_660_000L, lastUpdatedMillis = 3_600_000L)
        assertFalse(entry.isInCooldown(1_800_000L))
        assertEquals(0L, entry.remainingMinutes(1_800_000L))
        assertTrue(entry.isInCooldown(3_600_000L))
        assertEquals(1L, entry.remainingMinutes(3_600_000L))
        assertFalse(entry.isInCooldown(3_660_000L))
    }

    @Test
    fun `overlapping failures preserve the full streak and the pause`() {
        val health = RadarSourceHealth
        val source = 991L
        val workers = 8
        val start = CyclicBarrier(workers)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val requests = List(workers) {
                pool.submit {
                    start.await(5, TimeUnit.SECONDS)
                    repeat(8) { health.recordFailure(source, "fixture", httpCode = 500) }
                }
            }
            requests.forEach { it.get(10, TimeUnit.SECONDS) }
            health.recordSuccess(source)
            val entry = health.entries.value.getValue(source)
            assertEquals(workers * 8, entry.consecutiveFailures)
            assertEquals(RadarHealthPolicy.TRANSPORT_PAUSE_MS, entry.cooldownUntilMillis - entry.lastUpdatedMillis)
        } finally {
            pool.shutdownNow()
            health.clearSource(source)
        }
    }
    // KMK <--
}
