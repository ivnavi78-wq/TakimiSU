package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// KMK -->
class BackupReadGuardTest {
    @Test
    fun `idle limit aborts a single blocked read even when the proxy returns EOF`() {
        val close = CountDownLatch(1)
        BackupReadGuard(100, {}).use { guard ->
            assertThrows(InterruptedIOException::class.java) {
                guard.during(close::countDown) {
                    assertTrue(close.await(5, TimeUnit.SECONDS))
                    -1
                }
            }
        }
    }

    @Test
    fun `cancellation survives a provider error while closing`() {
        val close = CountDownLatch(1)
        val cancellation = CancellationException("cancelled")
        BackupReadGuard(30_000, { throw cancellation }).use { guard ->
            val failure = assertThrows(CancellationException::class.java) {
                guard.during(close::countDown) {
                    assertTrue(close.await(5, TimeUnit.SECONDS))
                    throw IOException("descriptor closed")
                }
            }
            assertSame(cancellation, failure)
        }
    }

    @Test
    fun `local work between reads does not spend the next read budget`() {
        val clock = AtomicLong()
        val polled = CountDownLatch(1)
        val abort = CountDownLatch(1)
        BackupReadGuard(100, polled::countDown, clock::get).use { guard ->
            guard.during(abort::countDown) { clock.set(75) }
            clock.set(100_000)
            val result = guard.during(abort::countDown) {
                assertTrue(polled.await(5, TimeUnit.SECONDS))
                22
            }
            assertEquals(22, result)
            assertEquals(1L, abort.count)
        }
    }

    @Test
    fun `unexpected read failure is not reported as a timeout`() {
        val expected = IOException("read failed")
        BackupReadGuard(30_000, {}).use { guard ->
            assertSame(expected, assertThrows(IOException::class.java) { guard.during({}) { throw expected } })
        }
    }
}
// KMK <--
