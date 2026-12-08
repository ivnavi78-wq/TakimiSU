package eu.kanade.tachiyomi.network.interceptor

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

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
}
