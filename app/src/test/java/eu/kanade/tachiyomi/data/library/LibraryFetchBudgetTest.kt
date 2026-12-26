package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.LibraryCallCancellation.Event
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

// KMK -->
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryFetchBudgetTest {
    private suspend fun TestScope.read(
        seconds: Int = LibraryFetchBudget.AUTO,
        work: suspend ((Event) -> Unit) -> Int,
    ) = LibraryFetchBudget.fromSeconds(seconds).run(
        clock = { currentTime },
        watchdog = StandardTestDispatcher(testScheduler),
        fetch = work,
    )

    @Test
    fun `details and chapter pages can succeed beyond the old title limit with no retry`() = runTest {
        var calls = 0
        suspend fun pages(report: (Event) -> Unit): Int {
            repeat(4) {
                calls++
                delay(16_000)
                report(Event.COMPLETE)
            }
            return 250
        }
        val old = runCatching { read(20, ::pages) }.exceptionOrNull()
        assertTrue(old is LibraryFetchDeadline)
        assertEquals(20_000L, currentTime)
        calls = 0
        assertEquals(250, read(work = ::pages))
        assertEquals(4, calls)
        assertEquals(84_000L, currentTime)
    }

    @Test
    fun `an active large response may cross idle time but never the total ceiling`() = runTest {
        val size = read { report ->
            delay(10_000)
            report(Event.READING)
            delay(54_000)
            report(Event.COMPLETE)
            400
        }
        assertEquals(400, size)
        val error = runCatching {
            read { report ->
                report(Event.READING)
                awaitCancellation()
            }
        }.exceptionOrNull() as LibraryFetchDeadline
        assertFalse(error.idle)
        assertEquals(184_000L, currentTime)
    }

    @Test
    fun `requests and unsuccessful responses cannot renew a stalled source`() = runTest {
        val failure = runCatching {
            read { report ->
                delay(17_000)
                report(Event.REQUEST)
                delay(14_000)
                report(Event.REJECTED)
                awaitCancellation()
            }
        }.exceptionOrNull() as LibraryFetchDeadline
        assertEquals(35_000L, currentTime)
        assertTrue(failure.idle)
        assertEquals(Event.REJECTED, failure.lastHttpEvent)
    }

    @Test
    fun `only the idle window is renewed on progress and unbounded mode remains available`() = runTest {
        val e = runCatching {
            read { report ->
                repeat(10) {
                    delay(19_000)
                    report(Event.COMPLETE)
                }
                1
            }
        }.exceptionOrNull() as LibraryFetchDeadline
        assertFalse(e.idle)
        assertEquals(120_000L, currentTime)
        assertEquals(
            2,
            read(0) {
                delay(150_000)
                2
            },
        )
    }

    @Test
    fun `a socket timeout and a cancelled work request keep their original meanings`() = runTest {
        val timeout = SocketTimeoutException("read")
        assertSame(
            timeout,
            runCatching {
                read {
                    delay(30_000)
                    throw timeout
                }
            }.exceptionOrNull(),
        )
        val task = async { read { awaitCancellation() } }
        runCurrent()
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
        assertEquals(30_000L, currentTime)
    }

    @Test
    fun `idle expiry closes the owned synchronous HTTP call before read timeout`() = runBlocking {
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .eventListenerFactory(LibraryCallCancellation)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val job = async(Dispatchers.IO) {
                runCatching {
                    LibraryFetchBudget(6_000, 1_500).run {
                        val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()
                        client.newCall(request).execute().use { it.code }
                    }
                }.exceptionOrNull()
            }
            server.accept().use { socket ->
                socket.soTimeout = 4_000
                assertTrue(socket.getInputStream().readBytes().isNotEmpty())
                val error = job.await() as LibraryFetchDeadline
                assertTrue(error.idle)
                assertEquals(Event.REQUEST, error.lastHttpEvent)
            }
        }
    }
}
// KMK <--
