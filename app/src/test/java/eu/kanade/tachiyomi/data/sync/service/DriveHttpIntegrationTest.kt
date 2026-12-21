package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.model.File
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Actual Google Java HTTP/media client over loopback; not proof of Google's server semantics. */
class DriveHttpIntegrationTest {
    private class Server(private val response: MockResponse) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return response
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val root: String get() = "http://127.0.0.1:${server.port}/"
        override fun close() = server.close()
    }

    private fun drive(server: Server) = Drive.Builder(
        NetHttpTransport(),
        GsonFactory.getDefaultInstance(),
        DriveHttpPolicy.guarded { request -> request.headers.setAuthorization("Bearer fixture-token") },
    ).setRootUrl(server.root).setApplicationName("fixture").build()

    @Test
    fun `direct media update sends validator and does not retry conflict`() {
        Server(MockResponse.Builder().code(412).addHeader("Content-Length", "0").build()).use { server ->
            val request = drive(server).files().update(
                "fixture-id",
                File().setName("fixture"),
                ByteArrayContent("application/octet-stream", byteArrayOf(1, 2, 3)),
            ).setFields("id,version")
            request.mediaHttpUploader.setDirectUploadEnabled(true)
            request.requestHeaders.setIfMatch("\"fixture-revision\"")
            assertThrows(Exception::class.java) { request.execute() }
            val sent = server.requests.single()
            assertEquals("\"fixture-revision\"", sent.headers["If-Match"])
            assertEquals("Bearer fixture-token", sent.headers["Authorization"])
        }
    }

    // KMK -->
    @Test
    fun `first Drive snapshot is one direct upload with a returned revision`() {
        val response = MockResponse.Builder().code(200)
            .addHeader("Content-Type", "application/json")
            .body("""{"id":"fixture-id","version":"1"}""")
            .build()
        Server(response).use { server ->
            val saved = DriveHttpPolicy.createSnapshot(
                drive(server),
                "fixture",
                ByteArrayContent("application/octet-stream", byteArrayOf(1, 2, 3)),
            )
            assertEquals("fixture-id", saved.id)
            assertEquals(1L, saved.version)
            val sent = server.requests.single()
            assertEquals("POST", sent.method)
            assertEquals("multipart", sent.url.queryParameter("uploadType"))
            assertEquals("Bearer fixture-token", sent.headers["Authorization"])
        }
    }

    @Test
    fun `failed first Drive upload does not send the snapshot to a redirected location`() {
        Server(MockResponse.Builder().code(200).body("{}").build()).use { target ->
            val redirect = MockResponse.Builder().code(307)
                .addHeader("Location", target.root + "session")
                .addHeader("Content-Length", "0")
                .build()
            Server(redirect).use { server ->
                assertThrows(Exception::class.java) {
                    DriveHttpPolicy.createSnapshot(
                        drive(server),
                        "fixture",
                        ByteArrayContent("application/octet-stream", byteArrayOf(4, 5, 6)),
                    )
                }
                assertEquals(1, server.requests.size)
                assertEquals(0, target.requests.size)
            }
        }
    }
    // KMK <--

    @Test
    fun `Drive transport does not forward credentials on redirect`() {
        Server(MockResponse.Builder().code(200).body("{}").build()).use { target ->
            Server(
                MockResponse.Builder().code(307)
                    .addHeader("Location", target.root + "redirect").addHeader("Content-Length", "0").build(),
            ).use { origin ->
                assertThrows(Exception::class.java) { drive(origin).files().get("fixture-id").execute() }
                assertEquals(1, origin.requests.size)
                assertEquals(0, target.requests.size)
            }
        }
    }
}
