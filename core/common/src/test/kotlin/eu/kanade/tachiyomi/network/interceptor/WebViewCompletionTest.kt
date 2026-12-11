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
import java.util.concurrent.locks.ReentrantReadWriteLock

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

    @Test
    fun `nested host write restores outer read holds after success and failure`() {
        val lock = ReentrantReadWriteLock()
        repeat(2) { lock.readLock().lock() }
        try {
            assertEquals(
                42,
                lock.withCancellableWrite({ false }) {
                    assertEquals(0, lock.readHoldCount)
                    assertEquals(1, lock.writeHoldCount)
                    42
                },
            )
            assertEquals(2, lock.readHoldCount)
            assertFalse(lock.isWriteLocked)
            assertThrows(IllegalStateException::class.java) {
                lock.withCancellableWrite({ false }) { error("Test failure") }
            }
            assertEquals(2, lock.readHoldCount)
            assertFalse(lock.isWriteLocked)
        } finally {
            repeat(2) { lock.readLock().unlock() }
        }
    }

    @Test
    fun `cancelled nested host upgrade restores outer read holds`() {
        val lock = ReentrantReadWriteLock()
        lock.readLock().lock()
        try {
            assertThrows(InterruptedIOException::class.java) {
                lock.withCancellableWrite({ true }) { error("Cancelled upgrade must not execute") }
            }
            assertEquals(1, lock.readHoldCount)
            assertFalse(lock.isWriteLocked)
        } finally {
            lock.readLock().unlock()
        }
    }

    @Test
    fun `reentrant host write preserves existing read and write ownership`() {
        val lock = ReentrantReadWriteLock()
        lock.writeLock().lock()
        lock.readLock().lock()
        try {
            lock.withCancellableWrite({ false }) {
                assertEquals(2, lock.writeHoldCount)
                assertEquals(1, lock.readHoldCount)
            }
            assertEquals(1, lock.writeHoldCount)
            assertEquals(1, lock.readHoldCount)
        } finally {
            lock.readLock().unlock()
            lock.writeLock().unlock()
        }
    }

    // KMK -->
    @Test
    fun `a cancelled nested upgrade restores both outer reads under reader contention`() {
        val lock = ReentrantReadWriteLock(true)
        val executor = Executors.newSingleThreadExecutor()
        val released = CountDownLatch(1)
        val hasReads = CountDownLatch(1)
        val upgrade = CountDownLatch(1)
        val outcome = executor.submit<Int> {
            lock.readLock().lock()
            lock.readLock().lock()
            try {
                hasReads.countDown()
                upgrade.await(3, TimeUnit.SECONDS)
                assertThrows(InterruptedIOException::class.java) {
                    lock.withCancellableWrite({ released.count == 0L }) { error("cancelled writer ran") }
                }
                lock.readHoldCount
            } finally {
                repeat(lock.readHoldCount) { lock.readLock().unlock() }
            }
        }
        try {
            check(hasReads.await(3, TimeUnit.SECONDS))
            lock.readLock().lock()
            try {
                upgrade.countDown()
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (!lock.hasQueuedThreads() && System.nanoTime() < until) Thread.sleep(1)
                check(lock.hasQueuedThreads())
                released.countDown()
            } finally {
                lock.readLock().unlock()
            }
            assertEquals(2, outcome.get(5, TimeUnit.SECONDS))
            assertEquals(0, lock.readLockCount)
        } finally {
            released.countDown()
            upgrade.countDown()
            executor.shutdownNow()
        }
    }
    // KMK <--
}
