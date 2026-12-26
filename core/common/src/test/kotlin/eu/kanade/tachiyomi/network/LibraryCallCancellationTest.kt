package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.LibraryCallCancellation.NotFoundStage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
    private fun ServerSocket.request(path: String = "/fixture") = Request.Builder().url("http://127.0.0.1:$localPort$path").build()

    private fun java.net.Socket.respond(status: Int, size: Int = 0) {
        soTimeout = 4000
        val input = getInputStream().bufferedReader()
        while (!input.readLine().isNullOrEmpty()) {
            // Consume the request headers.
        }
        val headers = "HTTP/1.1 $status Test\r\nConnection: close\r\nContent-Length: $size\r\n\r\n"
        getOutputStream().write(headers.toByteArray())
    }

    @Test
    fun `only a rejected HTTP 404 reports its route once`() = runBlocking {
        server().use { server ->
            val routes = mapOf(
                "/api/v2/titles/chapters/?branch_id=123" to NotFoundStage.CHAPTERS,
                "/api/v2/titles/chapters/123/" to NotFoundStage.CHAPTERS,
                "/api/v2/titles/chapters-extra/" to NotFoundStage.TITLE,
                "/api/v2/titles/example/?q=/api/v2/search/" to NotFoundStage.TITLE,
                "/api/v2/search/?q=example" to NotFoundStage.SEARCH,
                "/api/v2/search/catalog/" to NotFoundStage.SEARCH,
                "/unknown?next=/api/v2/titles/chapters/" to NotFoundStage.OTHER,
            )
            for ((path, stage) in routes) {
                for (status in listOf(200, 404, 429, 500)) {
                    val responder = async(Dispatchers.IO) { server.accept().use { it.respond(status) } }
                    val missing = mutableListOf<NotFoundStage>()
                    LibraryCallCancellation.duringFetch(onNotFound = { missing.add(it) }) {
                        client.newCall(server.request(path)).execute().use { assertEquals(status, it.code) }
                    }
                    responder.await()
                    assertEquals(if (status == 404) listOf(stage) else emptyList(), missing)
                }
            }
        }
    }

    @Test
    fun `cancellation between 404 headers and response body does not report a missing route`() = runBlocking {
        server().use { server ->
            val headers = CompletableDeferred<Unit>()
            val missing = java.util.concurrent.CopyOnWriteArrayList<NotFoundStage>()
            val worker = async(Dispatchers.IO) {
                LibraryCallCancellation.duringFetch(onNotFound = { missing.add(it) }) {
                    client.newCall(server.request("/api/v2/titles/example/")).execute().use {
                        assertEquals(404, it.code)
                        headers.complete(Unit)
                        it.body.string()
                    }
                }
            }
            server.accept().use { socket ->
                socket.respond(404, size = 100)
                withTimeout(4000L) { headers.await() }
                worker.cancelAndJoin()
                assertTrue(missing.isEmpty())
            }
        }
    }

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
