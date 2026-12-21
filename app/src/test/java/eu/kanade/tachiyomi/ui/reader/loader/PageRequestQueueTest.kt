package eu.kanade.tachiyomi.ui.reader.loader

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageRequestQueueTest {
    @Test
    fun `visible demand promotes preload without duplicate work`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            queue.offer(1, 0)
            queue.offer(2, 0)
            queue.offer(2, 1)
            assertEquals(2, queue.take()?.value)
            assertNull(queue.offer(2, 2))
            queue.finish(2)
            assertEquals(1, queue.take()?.value)
            queue.finish(1)
            queue.close()
            assertNull(queue.take())
        }
    }

    @Test
    fun `cancelling one demand leaves other demand and restores priority`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val preload = requireNotNull(queue.offer(1, 0))
            val visible = requireNotNull(queue.offer(1, 2))
            queue.offer(2, 1)
            queue.cancel(visible)
            assertEquals(2, queue.take()?.value)
            queue.finish(2)
            val work = requireNotNull(queue.take())
            assertEquals(1, work.value)
            assertEquals(0, work.priority)
            queue.cancel(preload)
            queue.finish(1)
            queue.close()
        }
    }

    @Test
    fun `cancelling stale ticket cannot remove a later retry`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val old = requireNotNull(queue.offer(1, 0))
            queue.cancel(old)
            queue.offer(1, 2)
            queue.cancel(old)
            assertEquals(1, queue.take()?.value)
            queue.finish(1)
            queue.close()
        }
    }

    @Test
    fun `empty queue wait is cancellable and closing wakes another consumer`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val first = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            first.cancelAndJoin()
            val second = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            queue.close()
            assertNull(second.await())
            assertNull(queue.offer(1, 1))
        }
    }

    @Test
    fun `cancelled notified consumer leaves work available to another waiter`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val first = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            queue.offer(7, 1)
            first.cancelAndJoin()
            assertEquals(7, second.await()?.value)
            queue.finish(7)
            queue.close()
        }
    }

    @Test
    fun `multiple waiting consumers drain independent pending pages`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val first = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { queue.take() }
            queue.offer(1, 0)
            queue.offer(2, 1)
            assertEquals(setOf(1, 2), setOf(first.await()?.value, second.await()?.value))
            queue.finish(1)
            queue.finish(2)
            queue.close()
        }
    }

    @Test
    fun `equal priority preserves FIFO and close discards only pending work`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            queue.offer(1, 1)
            queue.offer(2, 1)
            queue.offer(3, 1)
            assertEquals(1, queue.take()?.value)
            assertEquals(2, queue.take()?.value)
            queue.close()
            assertNull(queue.take())
            queue.finish(1)
            queue.finish(2)
        }
    }

    @Test
    fun `manual refresh promotes existing pending page and survives preload cancellation`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            val preload = requireNotNull(queue.offer(7, 0))
            queue.offer(7, 2, forceRefresh = true)
            queue.cancel(preload)
            val work = requireNotNull(queue.take())
            assertEquals(7, work.value)
            assertEquals(2, work.priority)
            assertTrue(work.forceRefresh)
            queue.finish(7)
            queue.close()
        }
    }

    @Test
    fun `cancelled force refresh demand does not change normal request`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            queue.offer(7, 1)
            val retry = requireNotNull(queue.offer(7, 2, forceRefresh = true))
            queue.cancel(retry)
            val work = requireNotNull(queue.take())
            assertEquals(1, work.priority)
            assertFalse(work.forceRefresh)
            queue.finish(7)
            queue.close()
        }
    }

    @Test
    fun `equal priority demands keep FIFO and independent refresh flags`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            queue.offer(1, 1)
            queue.offer(2, 1)
            val refresh = requireNotNull(queue.offer(1, 1, forceRefresh = true))
            queue.cancel(refresh)
            val first = requireNotNull(queue.take())
            assertEquals(1, first.value)
            assertEquals(1, first.priority)
            assertFalse(first.forceRefresh)
            queue.finish(1)
            assertEquals(2, queue.take()?.value)
            queue.finish(2)
            queue.close()
        }
    }

    @Test
    fun `retry preparation is not run for active or closed entries`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int> { it }
            var preparations = 0
            queue.offer(7, 2, forceRefresh = true) {
                preparations++
                true
            }
            assertEquals(7, queue.take()?.value)
            assertNull(
                queue.offer(7, 2, forceRefresh = true) {
                    preparations++
                    true
                },
            )
            queue.finish(7)
            queue.close()
            assertNull(
                queue.offer(8, 2, forceRefresh = true) {
                    preparations++
                    true
                },
            )
            assertEquals(1, preparations)
        }
    }

    // KMK -->
    @Test
    fun `visible jump interrupts just one preload and resumes it once in FIFO order`() = runBlocking {
        withTimeout(5_000) {
            val queue = PageRequestQueue<Int, Int>(2) { it }
            queue.offer(1, 0)
            queue.offer(2, 0)
            queue.offer(3, 0)
            val older = Job()
            val newer = Job()
            queue.bind(checkNotNull(queue.take()).key, older)
            queue.bind(checkNotNull(queue.take()).key, newer)
            queue.offer(4, 1)
            queue.offer(5, 1)
            assertTrue(older.isActive && newer.isCancelled)
            queue.finish(2, interrupted = true)
            for (id in 4..5) {
                assertEquals(id, queue.take()?.key)
                queue.finish(id)
            }
            assertEquals(2, queue.take()?.key)
            val resumed = Job()
            queue.bind(2, resumed)
            queue.offer(6, 1)
            assertTrue(older.isCancelled && resumed.isActive)
            queue.finish(1, interrupted = true)
            queue.finish(2)
            resumed.complete()
            for (id in listOf(6, 1, 3)) {
                assertEquals(id, queue.take()?.key)
                queue.finish(id)
            }
            queue.close()
        }
    }

    @Test
    fun `a visible holder joining speculative work retains it until its own cancellation`() = runBlocking {
        val queue = PageRequestQueue<Int, Int>(1) { it }
        val first = checkNotNull(queue.offer(1, 0))
        val owner = Job()
        queue.bind(checkNotNull(queue.take()).key, owner)
        val second = checkNotNull(queue.offer(1, 1, joinActive = true) { error("must not reset the transfer") })
        queue.cancel(first)
        queue.offer(2, 1)
        assertTrue(owner.isActive)
        queue.cancel(second)
        assertTrue(owner.isCancelled)
        // A new holder attaches as the interrupted socket unwinds.
        val replacement = checkNotNull(queue.offer(1, 2, joinActive = true))
        queue.finish(1, interrupted = true)
        queue.cancel(second)
        assertEquals(1, queue.take()?.key)
        queue.finish(replacement.key)
        assertEquals(2, queue.take()?.key)
        queue.finish(2)
        queue.close()
        assertNull(queue.take())
    }

    @Test
    fun `visible demand arriving before the transfer binds cancels the child only`() = runBlocking {
        val queue = PageRequestQueue<Int, Int>(1) { it }
        queue.offer(1, 0)
        val work = checkNotNull(queue.take())
        queue.offer(2, 1)
        val owner = Job()
        queue.bind(work.key, owner)
        assertTrue(owner.isCancelled)
        queue.finish(1, interrupted = true)
        assertEquals(2, queue.take()?.key)
        queue.finish(2) {
            assertFalse(queue.isActive(2))
            checkNotNull(queue.offer(2, 2, forceRefresh = true))
        }
        val retry = checkNotNull(queue.take())
        assertTrue(retry.forceRefresh && retry.key == 2)
        queue.finish(2)
        assertEquals(1, queue.take()?.key)
        queue.finish(1)
        queue.close()
    }
    // KMK <--
}
