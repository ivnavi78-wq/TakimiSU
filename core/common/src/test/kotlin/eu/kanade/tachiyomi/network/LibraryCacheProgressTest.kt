package eu.kanade.tachiyomi.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

// KMK -->
class LibraryCacheProgressTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun `a cached successful chapter response counts as progress and a cached error does not`() = runBlocking {
        Cache(directory, 1_048_576L).use { cache ->
            val client = OkHttpClient.Builder().cache(cache).proxy(Proxy.NO_PROXY)
                .eventListenerFactory(LibraryCallCancellation)
                .callTimeout(4, TimeUnit.SECONDS)
                .build()
            for (status in listOf(200, 404)) {
                ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                    server.soTimeout = 4_000
                    val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/$status").build()
                    val responder = async(Dispatchers.IO) {
                        server.accept().use { socket ->
                            socket.soTimeout = 4_000
                            val reader = socket.getInputStream().bufferedReader()
                            while (!reader.readLine().isNullOrEmpty()) {
                                // Consume the request headers.
                            }
                            val headers = "HTTP/1.1 $status Test\r\nCache-Control: public, max-age=3600\r\n" +
                                "Content-Length: 3\r\nConnection: close\r\n\r\nabc"
                            socket.getOutputStream().write(headers.toByteArray())
                        }
                    }
                    repeat(2) { pass ->
                        val events = mutableListOf<LibraryCallCancellation.Event>()
                        val missing = mutableListOf<LibraryCallCancellation.NotFoundStage>()
                        LibraryCallCancellation.duringFetch(
                            onEvent = { events.add(it) },
                            onNotFound = { missing.add(it) },
                        ) {
                            client.newCall(request).execute().use {
                                assertEquals(pass == 1, it.cacheResponse != null)
                                assertEquals(status, it.code)
                                assertEquals("abc", it.body.string())
                            }
                        }
                        val expected = if (status == 200) LibraryCallCancellation.Event.COMPLETE else LibraryCallCancellation.Event.REJECTED
                        assertEquals(expected, events.last())
                        val stages = if (status == 404) listOf(LibraryCallCancellation.NotFoundStage.OTHER) else emptyList()
                        assertEquals(stages, missing)
                    }
                    responder.await()
                }
            }
        }
    }
}
// KMK <--
