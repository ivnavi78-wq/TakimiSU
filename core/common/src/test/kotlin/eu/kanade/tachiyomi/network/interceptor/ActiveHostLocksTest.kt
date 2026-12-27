package eu.kanade.tachiyomi.network.interceptor

import org.junit.jupiter.api.Test
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

// KMK -->
class ActiveHostLocksTest {
    @Test
    fun nestedAndParallelCallsShareTheCounterUntilAllHaveLeft() {
        val registry = ActiveHostLocks()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = FutureTask {
            registry.withHost("catalogue") { state ->
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                registry.withHost("catalogue") { check(it === state && it.attempts == 1) }
            }
        }
        Thread(worker).start()
        try {
            check(entered.await(10, TimeUnit.SECONDS))
            registry.withHost("catalogue") { state ->
                state.attempts++
                registry.withHost("cdn") { check(it !== state && registry.size == 2) }
            }
            check(registry.size == 1)
        } finally {
            release.countDown()
        }
        worker.get(10, TimeUnit.SECONDS)
        check(registry.size == 0)
        repeat(500) { id ->
            val error = runCatching { registry.withHost("cdn$id") { throw InterruptedIOException() } }
            check(error.exceptionOrNull() is InterruptedIOException && registry.size == 0)
        }
        registry.withHost("catalogue") { check(it.attempts == 0) }
    }
}
// KMK <--
