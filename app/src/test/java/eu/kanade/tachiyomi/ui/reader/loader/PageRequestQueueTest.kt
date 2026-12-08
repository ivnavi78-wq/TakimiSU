package eu.kanade.tachiyomi.ui.reader.loader

import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
}
