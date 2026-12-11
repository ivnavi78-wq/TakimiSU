package tachiyomi.core.common.util.lang

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rx.Observable
import rx.subscriptions.Subscriptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// KMK -->
class RxCoroutineBridgeTest {
    @Test
    fun `cancellation releases an in-flight synchronous subscription before subscribe returns`() = runBlocking {
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val source = Observable.unsafeCreate<Int> { subscriber ->
            subscriber.add(Subscriptions.create { released.countDown() })
            started.countDown()
            released.await(10, TimeUnit.SECONDS)
        }
        val worker = launch(Dispatchers.IO) { source.awaitSingle() }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            worker.cancel()
            assertTrue(released.await(2, TimeUnit.SECONDS))
        } finally {
            released.countDown()
            worker.cancel()
            worker.join()
        }
    }

    @Test
    fun `synchronous source retains its value and single element contract`() {
        assertEquals(7, runBlocking { Observable.just(7).awaitSingle() })
        assertThrows(NoSuchElementException::class.java) { runBlocking { Observable.empty<Int>().awaitSingle() } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { Observable.just(1, 2).awaitSingle() } }
    }
}
// KMK <--
