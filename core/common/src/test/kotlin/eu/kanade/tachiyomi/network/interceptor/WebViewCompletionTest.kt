package eu.kanade.tachiyomi.network.interceptor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

class WebViewCompletionTest {
    @Test
    fun `already completed latch returns without waiting for timeout`() {
        awaitWebViewCompletion(CountDownLatch(0), { false }, 1000L)
    }

    @Test
    fun `cancelled request does not wait or accept completion`() {
        assertThrows(InterruptedIOException::class.java) {
            awaitWebViewCompletion(CountDownLatch(1), { true }, 1000L)
        }
        assertThrows(InterruptedIOException::class.java) {
            awaitWebViewCompletion(CountDownLatch(0), { true }, 1000L)
        }
    }

    @Test
    fun `cancellation is checked again during wait`() {
        val checks = AtomicInteger()
        assertThrows(InterruptedIOException::class.java) {
            awaitWebViewCompletion(CountDownLatch(1), { checks.incrementAndGet() > 1 }, 1000L)
        }
    }

    @Test
    fun `zero timeout returns without waiting`() {
        awaitWebViewCompletion(CountDownLatch(1), { false }, 0L)
    }

    @Test
    fun `cancelled host lock waiter exits without acquiring contended lock`() {
        val lock = ReentrantLock()
        val checks = AtomicInteger()
        val executor = Executors.newSingleThreadExecutor()
        lock.lock()
        try {
            val result = executor.submit<Boolean> {
                assertThrows(InterruptedIOException::class.java) {
                    withCancellableLock(lock, { checks.incrementAndGet() > 1 }) {
                        error("Cancelled waiter must not execute")
                    }
                }
                lock.isHeldByCurrentThread
            }
            assertFalse(result.get(5, TimeUnit.SECONDS))
        } finally {
            lock.unlock()
            executor.shutdownNow()
        }
    }

    @Test
    fun `host lock released when cancellation follows acquisition`() {
        val lock = ReentrantLock()
        val checks = AtomicInteger()
        assertThrows(InterruptedIOException::class.java) {
            withCancellableLock(lock, { checks.incrementAndGet() > 1 }) {
                error("Cancelled waiter must not execute")
            }
        }
        assertFalse(lock.isLocked)
    }

    @Test
    fun `host lock released after action succeeds or fails`() {
        val lock = ReentrantLock()
        assertEquals(42, withCancellableLock(lock, { false }) { 42 })
        assertFalse(lock.isLocked)
        assertThrows(IllegalStateException::class.java) {
            withCancellableLock(lock, { false }) { error("Test failure") }
        }
        assertFalse(lock.isLocked)
    }
}
