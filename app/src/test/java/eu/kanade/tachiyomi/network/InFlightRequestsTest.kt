package eu.kanade.tachiyomi.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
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
                assertEquals(99, requests.await("fixture") { calls.incrementAndGet(); 99 })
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
}
