package eu.kanade.tachiyomi.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class InFlightRequestsTest {
    @Test
    fun `overlapping waiters share one fetch and cancellation of one leaves the other active`() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val requests = InFlightRequests<String, Int>(scope)
                val calls = AtomicInteger()
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val first = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") {
                        calls.incrementAndGet()
                        started.complete(Unit)
                        release.await()
                        42
                    }
                }
                started.await()
                val second = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") {
                        calls.incrementAndGet()
                        -1
                    }
                }
                first.cancelAndJoin()
                release.complete(Unit)
                assertEquals(42, second.await())
                assertEquals(1, calls.get())
                assertEquals(
                    99,
                    requests.await("fixture") {
                        calls.incrementAndGet()
                        99
                    },
                )
                assertEquals(2, calls.get())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `last waiter cancellation cancels the fetch and allows retry`() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val requests = InFlightRequests<String, Int>(scope)
                val started = CompletableDeferred<Unit>()
                val finished = CompletableDeferred<Unit>()
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") {
                        try {
                            started.complete(Unit)
                            awaitCancellation()
                        } finally {
                            finished.complete(Unit)
                        }
                    }
                }
                started.await()
                waiter.cancelAndJoin()
                finished.await()
                assertEquals(7, requests.await("fixture") { 7 })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `retry waits for cancelled fetch cleanup without blocking cancelled caller`() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val releaseCleanup = CompletableDeferred<Unit>()
            try {
                val requests = InFlightRequests<String, Int>(scope)
                val started = CompletableDeferred<Unit>()
                val cleaning = CompletableDeferred<Unit>()
                val retryStarted = CompletableDeferred<Unit>()
                val first = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") {
                        try {
                            started.complete(Unit)
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) {
                                cleaning.complete(Unit)
                                releaseCleanup.await()
                            }
                        }
                    }
                }
                started.await()
                first.cancelAndJoin()
                cleaning.await()
                val abandoned = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") { error("Abandoned retry must not start") }
                }
                abandoned.cancelAndJoin()
                val retry = async(start = CoroutineStart.UNDISPATCHED) {
                    requests.await("fixture") {
                        retryStarted.complete(Unit)
                        42
                    }
                }
                assertFalse(retryStarted.isCompleted)
                releaseCleanup.complete(Unit)
                assertEquals(42, retry.await())
            } finally {
                releaseCleanup.complete(Unit)
                scope.cancel()
            }
        }
    }

    // KMK -->
    @Test
    fun `a blocked cancellation handler does not hold the shared request map`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelling = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val scope = CoroutineScope(kotlinx.coroutines.Dispatchers.IO + SupervisorJob())
        try {
            val requests = InFlightRequests<String, Int>(scope)
            val waiter = scope.async {
                requests.await("slow") {
                    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                        continuation.invokeOnCancellation {
                            cancelling.complete(Unit)
                            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        started.complete(Unit)
                    }
                }
            }
            withTimeout(5_000) { started.await() }
            waiter.cancel()
            withTimeout(5_000) { cancelling.await() }
            val other = scope.async { requests.await("other") { 7 } }
            assertEquals(7, withTimeout(3_000) { other.await() })
        } finally {
            release.countDown()
            scope.cancel()
        }
    }
    // KMK <--
}
