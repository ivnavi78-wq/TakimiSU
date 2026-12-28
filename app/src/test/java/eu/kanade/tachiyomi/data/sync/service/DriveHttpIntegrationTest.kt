package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeTokenRequest
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.GenericUrl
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Actual Google Java HTTP/media client over loopback; not proof of Google's server semantics. */
class DriveHttpIntegrationTest {
    // KMK -->
    private class Server(
        vararg responses: MockResponse,
        handler: ((RecordedRequest) -> MockResponse)? = null,
    ) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return handler?.invoke(request) ?: responses[(requests.size - 1).coerceAtMost(responses.lastIndex)]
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
            setRequestInitializer(DriveHttpPolicy.guardedTokenRequest())
        }
        .build()
        .apply { refreshToken = "fixture-refresh" }

    private fun codeRequest(server: Server) = GoogleAuthorizationCodeTokenRequest(
        NetHttpTransport(),
        GsonFactory.getDefaultInstance(),
        "fixture-client",
        "fixture-secret",
        "fixture-code",
        "fixture:/callback",
    ).apply { setTokenServerUrl(GenericUrl(server.root + "token")) }

    @Test
    fun `an obsolete grant stops before the token endpoint or before publishing its result`() {
        for (expiredBeforeRequest in listOf(false, true)) {
            Server(json("""{"access_token":"issued","refresh_token":"new","token_type":"Bearer"}""")).use { server ->
                val grants = DriveAuthorizationAttempts({ 0L })
                val attempt = grants.begin("old")
                check(grants.consume(attempt.state) === attempt)
                if (expiredBeforeRequest) grants.invalidate()
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.exchangeCode(codeRequest(server), attempt) {
                        if (server.requests.isNotEmpty()) grants.begin("next")
                        check(grants.awaitingExchange(attempt))
                    }
                }
                check(!grants.complete(attempt) { error("stale credentials") })
                if (expiredBeforeRequest) {
                    assertEquals(0, server.requests.size)
                } else {
                    val sent = server.requests.single()
                    assertEquals("/token", sent.url.encodedPath)
                    check("code_verifier=${attempt.verifier}" in checkNotNull(sent.body).utf8().split('&'))
                }
            }
        }
    }

    @Test
    fun `a partial token response is not a grant or a refresh`() {
        val response = json("""{"access_token":"issued","refresh_token":"new","token_type":"Bearer"}""")
        for (invalid in listOf(response.newBuilder().code(206).build(), response.newBuilder().addHeader("Content-Range", "bytes 0-1/2").build())) {
            Server(invalid).use { server ->
                val auth = credential(server)
                assertThrows(IOException::class.java) { DriveHttpPolicy.refreshAccess(auth) }
                assertEquals("fixture-refresh", auth.refreshToken)
                assertEquals(null, auth.accessToken)
                val attempt = DriveAuthorizationAttempts({ 0L }).begin("")
                assertThrows(IOException::class.java) { DriveHttpPolicy.exchangeCode(codeRequest(server), attempt) {} }
                assertEquals(2, server.requests.size)
            }
        }
    }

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

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun listing(vararg ids: String, next: String? = null, version: Long = 7): MockResponse {
        val rows = ids.joinToString(",") { """{"id":"$it","version":"$version","name":"fixture"}""" }
        val cursor = if (next == null) "" else ""","nextPageToken":"$next""""
        return json("""{"files":[$rows]$cursor}""")
    }

    @Test
    fun `absent null or unrelated files are not permission to create a new snapshot`() {
        val wrong = """{"files":[{"id":"remote","name":"other","version":"1"}]}"""
        for (body in listOf("{}", """{"files":null}""", wrong)) {
            Server(json(body)).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {}
                }
                assertEquals("GET", server.requests.single().method)
            }
        }
    }

    @Test
    fun `first upload refuses a rival on the last page even if the first page is empty`() {
        Server(listing(next = "next"), listing("rival")).use { server ->
            assertThrows(IllegalStateException::class.java) {
                DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {}
            }
            assertEquals(listOf("GET", "GET"), server.requests.map { it.method })
            assertEquals("next", server.requests.last().url.queryParameter("pageToken"))
        }
    }

    @Test
    fun `racing first upload leaves both snapshots intact and never retries or deletes`() {
        Server(listing(), metadata(7), listing(revision.id, next = "second"), listing("rival")).use { server ->
            assertThrows(IllegalStateException::class.java) {
                DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {}
            }
            assertEquals(listOf("GET", "POST", "GET", "GET"), server.requests.map { it.method })
        }
        Server(listing(revision.id, next = "second"), listing("rival")).use { server ->
            assertThrows(IllegalStateException::class.java) {
                DriveHttpPolicy.deleteUniqueSnapshot(drive(server), "fixture") {}
            }
            assertEquals(listOf("GET", "GET"), server.requests.map { it.method })
        }
    }

    @Test
    fun `two clients observing the same empty folder reject simultaneous creations`() {
        val emptyFolder = CyclicBarrier(2)
        val bothCreated = CyclicBarrier(2)
        val creates = AtomicInteger()
        Server { request ->
            when (request.method) {
                "GET" -> if (creates.get() == 0) {
                    emptyFolder.await(10, TimeUnit.SECONDS)
                    listing()
                } else {
                    listing("copy-1", "copy-2")
                }
                "POST" -> {
                    val id = creates.incrementAndGet()
                    bothCreated.await(10, TimeUnit.SECONDS)
                    metadata(7, "copy-$id")
                }
                else -> MockResponse.Builder().code(405).build()
            }
        }.use { server ->
            val pool = Executors.newFixedThreadPool(2)
            try {
                val results = List(2) {
                    pool.submit {
                        assertThrows(IllegalStateException::class.java) {
                            DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {}
                        }
                    }
                }
                results.forEach { it.get(25, TimeUnit.SECONDS) }
                assertEquals(listOf("GET", "GET", "POST", "POST", "GET", "GET"), server.requests.map { it.method })
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `the exact created or updated revision must be visible before applying locally`() {
        Server(listing(), metadata(7), listing(revision.id)).use { server ->
            DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {}
            assertEquals(listOf("GET", "POST", "GET"), server.requests.map { it.method })
        }
        for (changed in listOf(listing(), listing("rival"), listing(revision.id, version = 9))) {
            Server(listing(revision.id), metadata(8), changed).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, revision, tag) {}
                }
                assertEquals(listOf("GET", "POST", "GET"), server.requests.map { it.method })
                assertEquals(tag, server.requests[1].headers["If-Match"])
            }
        }
    }

    @Test
    fun `a changed account after listing or after upload stops before the next request`() {
        for (cutoff in listOf(1, 2)) {
            Server(listing(), metadata(7), listing(revision.id)).use { server ->
                assertThrows(IllegalStateException::class.java) {
                    DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, null, null) {
                        check(server.requests.size < cutoff)
                    }
                }
                assertEquals(cutoff, server.requests.size)
            }
        }
    }

    @Test
    fun `conflict stops before confirmation and cannot leak the response into diagnostics`() {
        val conflict = json("""{"error":{"message":"fixture-private"}}""").newBuilder().code(412).build()
        Server(listing(revision.id), conflict).use { server ->
            val error = assertThrows(IOException::class.java) {
                DriveHttpPolicy.publishSnapshot(drive(server), "fixture", payload, revision, tag) {}
            }
            assertEquals("Google Drive HTTP 412", error.message)
            assertEquals(null, error.cause)
            assertEquals(2, server.requests.size)
        }
    }

    @Test
    fun `deletion requires an empty confirmed listing and does not chase a new revision`() {
        for (changed in listOf(false, true)) {
            val last = if (changed) listing("rival") else listing()
            Server(listing(revision.id), metadata(7), MockResponse.Builder().code(204).build(), last).use { server ->
                if (changed) {
                    assertThrows(IllegalStateException::class.java) {
                        DriveHttpPolicy.deleteUniqueSnapshot(drive(server), "fixture") {}
                    }
                } else {
                    assertEquals(true, DriveHttpPolicy.deleteUniqueSnapshot(drive(server), "fixture") {})
                }
                assertEquals(listOf("GET", "GET", "DELETE", "GET"), server.requests.map { it.method })
                assertEquals(tag, server.requests[2].headers["If-Match"])
            }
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
