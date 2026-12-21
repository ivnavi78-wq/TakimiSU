package eu.kanade.tachiyomi.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.system.measureTimeMillis

// KMK -->
class LibraryCallCancellationTest {
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .eventListenerFactory(LibraryCallCancellation)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private fun server() = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
    private fun ServerSocket.request() = Request.Builder().url("http://127.0.0.1:$localPort/fixture").build()

    @Test
    fun `deadline closes a synchronous socket even when the extension has no Rx subscriber yet`() = runBlocking {
        server().use { server ->
            val request = server.request()
            val notified = java.util.concurrent.atomic.AtomicBoolean()
            val events = java.util.concurrent.CopyOnWriteArrayList<LibraryCallCancellation.Event>()
            val duration = measureTimeMillis {
                val result = withTimeoutOrNull(1000L) {
                    LibraryCallCancellation.duringFetch(onCancelling = { notified.set(true) }, onEvent = { events.add(it) }) {
                        withContext(Dispatchers.IO) { client.newCall(request).execute().use { it.code } }
                    }
                }
                assertNull(result)
                assertTrue(notified.get())
                assertEquals(LibraryCallCancellation.Event.REQUEST, events.last())
            }
            assertTrue(duration < 5000L, "fetch took $duration ms")
            server.accept().use { socket ->
                socket.soTimeout = 2000
                assertTrue(socket.getInputStream().readBytes().isNotEmpty())
            }
        }
    }

    @Test
    fun `stop interrupts only the current fetch even on a shared client and host`() = runBlocking {
        server().use { server ->
            val request = server.request()
            val readerCall = client.newCall(request)
            val reader = async(Dispatchers.IO) { runCatching { readerCall.execute().use { it.code } } }
            try {
                server.accept().use {
                    val worker = async(Dispatchers.IO) {
                        LibraryCallCancellation.duringFetch { client.newCall(request).execute().close() }
                    }
                    server.accept().use {
                        val wait = measureTimeMillis { worker.cancelAndJoin() }
                        assertTrue(wait < 3000L, "stop took $wait ms")
                        assertFalse(readerCall.isCanceled())
                        assertTrue(reader.isActive)
                    }
                    readerCall.cancel()
                    reader.cancelAndJoin()
                }
            } finally {
                readerCall.cancel()
                reader.cancelAndJoin()
            }
        }
    }
}
// KMK <--
