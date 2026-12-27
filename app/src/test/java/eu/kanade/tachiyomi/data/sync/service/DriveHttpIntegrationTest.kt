package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.googleapis.auth.oauth2.GoogleCredential
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Actual Google Java HTTP/media client over loopback; not proof of Google's server semantics. */
class DriveHttpIntegrationTest {
    // KMK -->
    private class Server(private val response: MockResponse, private val next: MockResponse? = null) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return if (requests.size == 1) response else next ?: response
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val root: String get() = "http://127.0.0.1:${server.port}/"
        override fun close() = server.close()
    }

    // KMK <--

    private fun drive(server: Server) = Drive.Builder(
        NetHttpTransport(),
        GsonFactory.getDefaultInstance(),
        DriveHttpPolicy.guarded { request -> request.headers.setAuthorization("Bearer fixture-token") },
    ).setRootUrl(server.root).setApplicationName("fixture").build()

    // KMK -->
    private val revision = DriveRevision("fixture-id", 7)
    private val tag = "\"fixture-revision\""
    private val payload = ByteArrayContent("application/octet-stream", byteArrayOf(1, 2, 3))

    private fun metadata(version: Long, id: String = revision.id) = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .addHeader("ETag", tag)
        .body("""{"id":"$id","version":"$version"}""")
        .build()

    @Test
    fun `authorization requests appData only and rejects incomplete grants`() {
        assertEquals(listOf(DriveScopes.DRIVE_APPDATA), DriveHttpPolicy.authorizationScopes)
        DriveHttpPolicy.requireAppDataGrant(null)
        DriveHttpPolicy.requireAppDataGrant("openid ${DriveScopes.DRIVE_APPDATA}")
        for (scope in listOf("", DriveScopes.DRIVE_FILE, "${DriveScopes.DRIVE_APPDATA}.other")) {
            assertThrows(IllegalStateException::class.java) { DriveHttpPolicy.requireAppDataGrant(scope) }
        }
    }

    private fun credential(server: Server) = GoogleCredential.Builder()
        .setJsonFactory(GsonFactory.getDefaultInstance())
        .setTransport(NetHttpTransport())
        .setClientSecrets("fixture-client", "fixture-secret")
        .apply {
            setTokenServerEncodedUrl(server.root + "token")
            setRequestInitializer(DriveHttpPolicy.guarded())
        }
        .build()
        .apply { refreshToken = "fixture-refresh" }

    @Test
    fun `refresh preserves an omitted refresh token and accepts a rotated one`() {
        for (rotated in listOf(false, true)) {
            val replacement = if (rotated) ""","refresh_token":"rotated"""" else ""
            val response = MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"access_token":"new-access","token_type":"Bearer"$replacement}""").build()
            Server(response).use { server ->
                val auth = credential(server)
                assertEquals("new-access", DriveHttpPolicy.refreshAccess(auth))
                assertEquals(if (rotated) "rotated" else "fixture-refresh", auth.refreshToken)
                assertEquals("/token", server.requests.single().url.encodedPath)
            }
        }
    }

    @Test
    fun `expired or malformed credentials do not expose token endpoint diagnostics`() {
        for (code in listOf(400, 503)) {
            val response = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json")
                .body("""{"error":"invalid_grant","error_description":"fixture-secret"}""").build()
            Server(response).use { server ->
                val failure = assertThrows(IOException::class.java) { DriveHttpPolicy.refreshAccess(credential(server)) }
                assertEquals(if (code == 400) "Google Drive authorization expired" else "Google Drive token refresh failed", failure.message)
                assertEquals(null, failure.cause)
                assertEquals(1, server.requests.size)
            }
        }
    }

    @Test
    fun `an incomplete listing is never an empty remote snapshot`() {
        val response = MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"incompleteSearch":true,"files":[]}""").build()
        Server(response).use { server ->
            assertThrows(IllegalStateException::class.java) { DriveHttpPolicy.listPage(drive(server), "fixture", null) }
            assertEquals("appDataFolder", server.requests.single().url.queryParameter("spaces"))
        }
    }

    @Test
    fun `a strong media validator travels with the whole snapshot`() {
        val response = MockResponse.Builder().addHeader("ETag", tag).body("complete").build()
        Server(response).use { server ->
            val read = DriveHttpPolicy.readSnapshot(drive(server), revision.id) { it.reader().readText() }
            assertEquals("complete" to tag, read)
            assertEquals("media", server.requests.single().url.queryParameter("alt"))
        }
    }

    @Test
    fun `partial reads and ambiguous validators fail before parsing`() {
        for (response in listOf(
            MockResponse.Builder().code(206).addHeader("ETag", tag),
            MockResponse.Builder().addHeader("Content-Range", "bytes 0-3/10").addHeader("ETag", tag),
            MockResponse.Builder().addHeader("ETag", tag).addHeader("ETag", "\"other\""),
            MockResponse.Builder().addHeader("ETag", "W/$tag"),
            MockResponse.Builder(),
        )) {
            Server(response.body("data").build()).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.readSnapshot(drive(server), revision.id) { throw AssertionError("unexpected decode") }
                }
            }
        }
    }

    @Test
    fun `an upload acknowledgement must advance the same file`() {
        for (response in listOf(metadata(6), metadata(7), metadata(8, "other"))) {
            Server(response).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.replaceSnapshot(drive(server), revision, tag, "fixture", payload)
                }
                assertEquals(1, server.requests.size)
            }
        }
        Server(metadata(8)).use { server ->
            val saved = DriveHttpPolicy.replaceSnapshot(drive(server), revision, tag, "fixture", payload)
            assertEquals(8L, saved.version)
        }
    }

    @Test
    fun `pending partial and multi status results do not establish a Drive commit`() {
        for (code in listOf(202, 206, 207)) {
            val response = metadata(8).newBuilder().code(code).build()
            Server(response).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.createSnapshot(drive(server), "fixture", payload)
                }
                assertEquals(1, server.requests.size)
            }
            Server(response).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.replaceSnapshot(drive(server), revision, tag, "fixture", payload)
                }
                assertEquals(1, server.requests.size)
            }
            Server(metadata(7), response).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.deleteSnapshot(drive(server), revision) {}
                }
                assertEquals(listOf("GET", "DELETE"), server.requests.map { it.method })
            }
        }
        Server(metadata(7), MockResponse.Builder().code(204).build()).use { server ->
            DriveHttpPolicy.deleteSnapshot(drive(server), revision) {}
            assertEquals(tag, server.requests.last().headers["If-Match"])
        }
    }

    @Test
    fun `a changed revision or account prevents delete`() {
        Server(metadata(8)).use { server ->
            assertThrows(IllegalStateException::class.java) {
                DriveHttpPolicy.deleteSnapshot(drive(server), revision) {}
            }
            assertEquals("GET", server.requests.single().method)
        }
        Server(metadata(7)).use { server ->
            var checks = 0
            assertThrows(IllegalStateException::class.java) {
                DriveHttpPolicy.deleteSnapshot(drive(server), revision) { check(++checks == 1) }
            }
            assertEquals("GET", server.requests.single().method)
        }
    }

    @Test
    fun `delete sends the metadata precondition once and propagates conflict`() {
        val conflict = MockResponse.Builder().code(412).addHeader("Content-Length", "0").build()
        Server(metadata(7), conflict).use { server ->
            assertThrows(Exception::class.java) { DriveHttpPolicy.deleteSnapshot(drive(server), revision) {} }
            assertEquals(listOf("GET", "DELETE"), server.requests.map { it.method })
            assertEquals(tag, server.requests.last().headers["If-Match"])
        }
    }

    @Test
    fun `direct media update sends validator and does not retry conflict`() {
        Server(MockResponse.Builder().code(412).addHeader("Content-Length", "0").build()).use { server ->
            assertThrows(Exception::class.java) {
                DriveHttpPolicy.replaceSnapshot(drive(server), revision, tag, "fixture", payload)
            }
            val sent = server.requests.single()
            assertEquals("\"fixture-revision\"", sent.headers["If-Match"])
            assertEquals("Bearer fixture-token", sent.headers["Authorization"])
        }
    }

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
