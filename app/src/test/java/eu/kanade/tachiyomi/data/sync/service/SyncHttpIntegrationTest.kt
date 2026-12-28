package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncConnectionGeneration
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Real OkHttp requests over loopback; never contacts a provider or reads user data. */
class SyncHttpIntegrationTest {
    private enum class Backend(val id: Int, val contentPath: String) {
        SYNCYOMI(1, "/api/sync/content"),
        WEBDAV(3, "/backup.proto"),
    }

    // KMK -->
    private val yomiRevisions = listOf(
        "uuid=12345678-1234-4abc-8def-123456789abc" to "uuid=abcdef12-3456-4789-8abc-123456789abc",
        "seq=42" to "seq=43",
    )

    private fun Backend.createMethods() = when (this) {
        Backend.SYNCYOMI -> listOf("GET", "GET", "PUT")
        Backend.WEBDAV -> listOf("GET", "PUT")
    }
    // KMK <--

    private val proto = ProtoBuf
    private val snapshot = Backup(listOf(BackupManga(source = 7, url = "/fixture", title = "Fixture")))
    private val payload = proto.encodeToByteArray(Backup.serializer(), snapshot)
    private val tag = "\"fixture-revision\""

    private data class Seen(
        val method: String,
        val path: String,
        val ifMatch: String?,
        val ifNoneMatch: String?,
        val cacheControl: String?,
        val authenticated: Boolean,
        val body: ByteArray,
    )

    private class Exchange(request: RecordedRequest) {
        val requestPath = request.url.encodedPath
        val device = request.headers["X-Device-ID"]
        val requestMethod = request.method
        val ifMatch = request.headers["If-Match"]
        val body = request.body?.toByteArray()
        val responseHeaders = Headers.Builder()
        var response: MockResponse? = null
            private set

        // KMK -->
        fun dropReply() {
            response = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        }
        // KMK <--

        fun reply(code: Int, body: ByteArray = byteArrayOf()) {
            check(response == null)
            response = MockResponse.Builder()
                .code(code)
                .headers(responseHeaders.build())
                .apply {
                    if (body.isNotEmpty()) {
                        body(Buffer().write(body))
                    } else if (code != 204) {
                        addHeader("Content-Length", "0")
                    }
                }
                .build()
        }
    }

    private class Server(respond: (Exchange) -> Unit) : AutoCloseable {
        val seen = CopyOnWriteArrayList<Seen>()
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val headers = request.headers
                    seen += Seen(
                        request.method,
                        request.url.encodedPath,
                        headers["If-Match"],
                        headers["If-None-Match"],
                        headers["Cache-Control"],
                        headers["X-API-Token"] == "fixture-token" ||
                            headers["Authorization"] == "Basic Zml4dHVyZTpwYXNz",
                        request.body?.toByteArray() ?: byteArrayOf(),
                    )
                    val exchange = Exchange(request)
                    respond(exchange)
                    return checkNotNull(exchange.response)
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val url: String get() = "http://127.0.0.1:${server.port}"

        override fun close() = server.close()
    }

    private fun service(backend: Backend, url: String, folder: String = ""): Pair<SyncService, InMemoryPreference<Int>> {
        val selected = InMemoryPreference("sync_service", backend.id, 0)
        val prefs = mockk<SyncPreferences> {
            every { getSyncSettings() } returns SyncSettings()
            every { syncService() } returns selected
            every { connectionIdentity(backend.id) } returns emptyList()
            every { clientHost() } returns InMemoryPreference("host", url, "")
            every { clientAPIKey() } returns InMemoryPreference("key", "fixture-token", "")
            every { webDavUrl() } returns InMemoryPreference("url", url, "")
            every { webDavFolder() } returns InMemoryPreference("folder", folder, "")
            every { webDavUsername() } returns InMemoryPreference("user", "fixture", "")
            every { webDavPassword() } returns InMemoryPreference("password", "pass", "")
        }
        val service = when (backend) {
            Backend.SYNCYOMI -> SyncYomiSyncService(mockk(), Json, prefs, mockk(relaxed = true), proto)
            Backend.WEBDAV -> WebDavSyncService(mockk(), Json, prefs, mockk(relaxed = true), proto)
        }
        return service to selected
    }

    private fun sync(service: SyncService, backup: Backup = snapshot, beforeUpload: suspend () -> Unit = {}): Backup? =
        runBlocking { withTimeout(10_000) { service.doSync(SyncData(backup = backup), beforeUpload) } }

    private fun Server.content(backend: Backend) = seen.filter { it.path == backend.contentPath }

    @Test
    fun `first upload uses create-only precondition and fresh authenticated requests`() {
        for (backend in Backend.entries) {
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> exchange.reply(404)
                    "PUT" -> exchange.reply(201)
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                assertNotNull(sync(service))
                val requests = server.content(backend)
                // KMK -->
                assertEquals(backend.createMethods(), requests.map { it.method })
                assertTrue(requests.dropLast(1).all { it.ifMatch == null && it.ifNoneMatch == null })
                // KMK <--
                assertTrue(requests.all { it.authenticated && it.cacheControl.orEmpty().contains("no-cache") })
                assertEquals("*", requests.last().ifNoneMatch)
                assertEquals(null, requests.last().ifMatch)
                assertEquals("/fixture", proto.decodeFromByteArray(Backup.serializer(), requests.last().body).backupManga.single().url)
            }
        }
    }

    // KMK -->
    @Test
    fun deprecatedSyncYomiRequiresTheEmptyV1RevisionAfterReservation() {
        for (scenario in listOf("reserved", "already-reserved", "occupied", "payload", "no-tag", "unsupported", "lost")) {
            var initialized = scenario == "already-reserved"
            Server { exchange ->
                when {
                    exchange.requestPath == "/api/sync/v2/merge" -> {
                        initialized = true
                        when {
                            exchange.device != "takimisu-v1-bootstrap" || exchange.body?.isNotEmpty() == true -> exchange.reply(400)
                            scenario == "unsupported" -> exchange.reply(404)
                            scenario == "lost" -> exchange.dropReply()
                            else -> {
                                // A v2 response can have a different revision. It cannot authorize a v1 write.
                                exchange.responseHeaders.add("ETag", "seq=45")
                                exchange.reply(200)
                            }
                        }
                    }
                    exchange.requestMethod == "GET" && !initialized -> {
                        exchange.responseHeaders.add("Deprecation", "true")
                        exchange.reply(404)
                    }
                    exchange.requestMethod == "GET" -> {
                        if (scenario != "no-tag") {
                            exchange.responseHeaders.add("ETag", if (scenario == "occupied") "seq=1" else "seq=0")
                        }
                        exchange.reply(200, if (scenario == "payload") payload else byteArrayOf())
                    }
                    exchange.requestMethod == "PUT" -> exchange.reply(if (exchange.ifMatch == "seq=0") 200 else 412)
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(Backend.SYNCYOMI, server.url)
                if (scenario in listOf("reserved", "already-reserved")) {
                    assertNotNull(sync(service))
                    val put = server.seen.single { it.method == "PUT" }
                    assertEquals("seq=0", put.ifMatch)
                    assertEquals(null, put.ifNoneMatch)
                } else {
                    assertThrows(Exception::class.java, { sync(service) }, scenario)
                    assertFalse(server.seen.any { it.method == "PUT" })
                }
                val reservations = server.seen.filter { it.path.endsWith("/v2/merge") }
                assertEquals(if (scenario == "already-reserved") 0 else 1, reservations.size)
                assertTrue(reservations.all { it.authenticated && it.body.isEmpty() && it.method == "POST" })
            }
        }
    }

    @Test
    fun `SyncYomi stops if a rival publishes between the first missing snapshot and creation`() {
        for (status in listOf(200, 401, 503)) {
            val published = AtomicBoolean()
            Server { exchange ->
                when {
                    exchange.requestMethod != "GET" -> exchange.reply(204)
                    !published.get() -> exchange.reply(404)
                    status == 200 -> {
                        exchange.responseHeaders.add("ETag", "seq=42")
                        exchange.reply(200, payload)
                    }
                    else -> exchange.reply(status)
                }
            }.use { server ->
                val (service) = service(Backend.SYNCYOMI, server.url)
                assertThrows(Exception::class.java) { sync(service) { published.set(true) } }
                assertTrue(published.get())
                val requests = server.content(Backend.SYNCYOMI)
                assertEquals(listOf("GET", "GET"), requests.map { it.method }, "second GET status $status")
                assertTrue(requests.all { it.authenticated && it.cacheControl.orEmpty().contains("no-cache") })
                assertTrue(requests.all { it.ifMatch == null && it.ifNoneMatch == null })
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
            }
        }
    }

    @Test
    fun `SyncYomi 1_9_1 raw revisions reach If-Match unchanged and lost replies require new revision and exact bytes`() {
        for ((previous, next) in yomiRevisions) {
            for (scenario in listOf("accepted", "confirmed", "stale", "different")) {
                val uploaded = AtomicReference<ByteArray?>()
                Server { exchange ->
                    when (exchange.requestMethod) {
                        "GET" -> {
                            val bytes = uploaded.get()
                            val revision = if (bytes == null || scenario == "stale") previous else next
                            exchange.responseHeaders.add("ETag", revision)
                            val actual = when {
                                bytes == null -> payload
                                scenario == "different" -> bytes + 0.toByte()
                                else -> bytes
                            }
                            exchange.reply(200, actual)
                        }
                        "PUT" -> {
                            uploaded.set(checkNotNull(exchange.body))
                            if (scenario == "accepted") exchange.reply(204) else exchange.dropReply()
                        }
                        else -> exchange.reply(204)
                    }
                }.use { server ->
                    val (service) = service(Backend.SYNCYOMI, server.url)
                    if (scenario == "accepted" || scenario == "confirmed") {
                        assertNotNull(sync(service))
                    } else {
                        assertThrows(Exception::class.java) { sync(service) }
                        assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
                    }
                    val requests = server.content(Backend.SYNCYOMI)
                    val methods = if (scenario == "accepted") listOf("GET", "PUT") else listOf("GET", "PUT", "GET")
                    assertEquals(methods, requests.map { it.method }, "$previous/$scenario")
                    assertTrue(requests.all { it.authenticated && it.cacheControl.orEmpty().contains("no-cache") })
                    assertTrue(requests.all { it.ifNoneMatch == null })
                    assertEquals(previous, requests.single { it.method == "PUT" }.ifMatch)
                    assertTrue(requests.filter { it.method == "GET" }.all { it.ifMatch == null })
                }
            }
        }
    }

    @Test
    fun `provider revision syntax is isolated and malformed or ambiguous validators never authorize PUT`() {
        for (backend in Backend.entries) {
            val invalid = buildList {
                for ((raw, _) in yomiRevisions) {
                    if (backend == Backend.WEBDAV) add(listOf(raw))
                    add(listOf("W/$raw"))
                    add(listOf(raw, raw))
                    add(listOf(raw, tag))
                }
                add(listOf("uuid=not-a-uuid"))
                add(listOf("seq=42x"))
                add(listOf("seq=42, seq=43"))
            }
            for (values in invalid) {
                Server { exchange ->
                    if (exchange.requestMethod == "GET") {
                        for (value in values) exchange.responseHeaders.add("ETag", value)
                        exchange.reply(200, payload)
                    } else {
                        exchange.reply(204)
                    }
                }.use { server ->
                    val (service) = service(backend, server.url)
                    assertThrows(Exception::class.java, { sync(service) }, "$backend/$values")
                    assertEquals(listOf("GET"), server.content(backend).map { it.method }, "$backend/$values")
                }
            }
        }
    }

    @Test
    fun `lost PUT response requires an exact fresh snapshot without ever replaying the upload`() {
        for (backend in Backend.entries) {
            for (scenario in listOf("created", "updated", "missing", "stale", "truncated", "trailing", "different", "weak", "partial")) {
                var stored: ByteArray? = null
                Server { exchange ->
                    val body = stored
                    when (exchange.requestMethod) {
                        "GET" -> when {
                            body == null && scenario == "created" -> exchange.reply(404)
                            body == null -> {
                                exchange.responseHeaders.add("ETag", tag)
                                exchange.reply(200, payload)
                            }
                            scenario == "missing" -> exchange.reply(404)
                            else -> {
                                val revision = when (scenario) {
                                    "stale" -> tag
                                    "weak" -> "W/$tag"
                                    else -> "\"next\""
                                }
                                exchange.responseHeaders.add("ETag", revision)
                                val actual = when (scenario) {
                                    "truncated" -> body.copyOf(body.size - 1)
                                    "trailing" -> body + 0.toByte()
                                    "different" -> body.copyOf().apply { this[lastIndex] = (last() + 1).toByte() }
                                    else -> body
                                }
                                exchange.reply(if (scenario == "partial") 206 else 200, actual)
                            }
                        }
                        "PUT" -> {
                            stored = checkNotNull(exchange.body)
                            exchange.dropReply()
                        }
                        else -> exchange.reply(204)
                    }
                }.use { server ->
                    val (service) = service(backend, server.url)
                    if (scenario == "created" || scenario == "updated") {
                        assertNotNull(sync(service))
                    } else {
                        assertThrows(Exception::class.java) { sync(service) }
                        assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
                    }
                    val requests = server.content(backend)
                    val upload = if (scenario == "created") backend.createMethods() else listOf("GET", "PUT")
                    assertEquals(upload + "GET", requests.map { it.method })
                    assertTrue(requests.all { it.authenticated && it.cacheControl.orEmpty().contains("no-cache") })
                    assertEquals(null, requests.last().ifMatch)
                    assertEquals(null, requests.last().ifNoneMatch)
                }
            }
        }
    }
    // KMK <--

    @Test
    fun `existing snapshot uses exact strong validator and rejects write conflict`() {
        for (backend in Backend.entries) {
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> {
                        exchange.responseHeaders.add("ETag", tag)
                        exchange.reply(200, payload)
                    }
                    "PUT" -> exchange.reply(412)
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                assertThrows(Exception::class.java) { sync(service) }
                val requests = server.content(backend)
                assertEquals(listOf("GET", "PUT"), requests.map { it.method })
                assertEquals(tag, requests.last().ifMatch)
                assertEquals(null, requests.last().ifNoneMatch)
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
            }
        }
    }

    @Test
    fun `partial or ambiguous remote snapshots never trigger upload`() {
        for (backend in Backend.entries) {
            for (scenario in listOf("partial", "range", "missing", "weak", "duplicate")) {
                Server { exchange ->
                    if (exchange.requestMethod == "GET") {
                        when (scenario) {
                            "partial" -> exchange.responseHeaders.add("ETag", tag)
                            "range" -> {
                                exchange.responseHeaders.add("ETag", tag)
                                exchange.responseHeaders.add("Content-Range", "bytes 0-0/1")
                            }
                            "weak" -> exchange.responseHeaders.add("ETag", "W/$tag")
                            "duplicate" -> {
                                exchange.responseHeaders.add("ETag", tag)
                                exchange.responseHeaders.add("ETag", tag)
                            }
                        }
                        exchange.reply(if (scenario == "partial") 206 else 200, payload)
                    } else {
                        exchange.reply(204)
                    }
                }.use { server ->
                    val (service) = service(backend, server.url)
                    assertThrows(Exception::class.java, { sync(service) }, "$backend/$scenario")
                    assertEquals(listOf("GET"), server.content(backend).map { it.method }, "$backend/$scenario")
                }
            }
        }
    }

    @Test
    fun `accepted and multi-status uploads do not report success`() {
        for (backend in Backend.entries) {
            for (status in listOf(202, 207)) {
                Server { exchange ->
                    exchange.reply(
                        when (exchange.requestMethod) {
                            "GET" -> 404
                            "PUT" -> status
                            else -> 204
                        },
                    )
                }.use { server ->
                    val (service) = service(backend, server.url)
                    assertThrows(Exception::class.java) { sync(service) }
                    // KMK -->
                    assertEquals(backend.createMethods(), server.content(backend).map { it.method })
                    // KMK <--
                    assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
                }
            }
        }
    }

    @Test
    fun `redirects cannot forward credentials to another origin`() {
        for (backend in Backend.entries) {
            for (redirectMethod in listOf("GET", "PUT")) {
                Server { it.reply(200, payload) }.use { target ->
                    Server { exchange ->
                        if (exchange.requestMethod == redirectMethod) {
                            exchange.responseHeaders.add("Location", target.url + "/redirect")
                            exchange.reply(307)
                        } else {
                            exchange.reply(if (exchange.requestMethod == "GET") 404 else 204)
                        }
                    }.use { server ->
                        val (service) = service(backend, server.url)
                        assertThrows(Exception::class.java) { sync(service) }
                        assertTrue(target.seen.isEmpty())
                        assertEquals(
                            // KMK -->
                            if (redirectMethod == "GET") listOf("GET") else backend.createMethods(),
                            // KMK <--
                            server.content(backend).map { it.method },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `cancellation and changed selection at upload boundary prevent write`() {
        for (backend in Backend.entries) {
            for (cancel in listOf(true, false)) {
                Server { exchange -> exchange.reply(if (exchange.requestMethod == "GET") 404 else 204) }.use { server ->
                    val (service, selected) = service(backend, server.url)
                    if (cancel) {
                        assertThrows(CancellationException::class.java) {
                            sync(service) { throw CancellationException("fixture cancellation") }
                        }
                    } else {
                        assertThrows(IllegalStateException::class.java) { sync(service) { selected.set(0) } }
                    }
                    assertEquals(listOf("GET"), server.content(backend).map { it.method })
                }
            }
        }
    }

    // KMK -->
    @Test
    fun `two clients interleaving writes reconcile a removal and reset before readding`() {
        fun snapshot(stamp: Long, favorite: Boolean, version: Long, reset: Boolean): Backup {
            val chapter = BackupChapter("/chapter", "Chapter", read = !reset, bookmark = !reset, version = version)
            val entry = BackupManga(
                7,
                "/fixture",
                "Fixture",
                chapters = listOf(chapter),
                favorite = favorite,
                favoriteModifiedAt = stamp,
                version = version,
            )
            return Backup(listOf(entry))
        }

        for (backend in Backend.entries) {
            for (removalFirst in listOf(false, true)) {
                // The title with the largest content version carries an older favorite clock.
                val removal = snapshot(200, false, 9, true)
                val refresh = snapshot(100, true, 11, false).apply { backupManga.single().chapters.single().version = 3 }
                val initial = snapshot(100, true, 1, false)
                var remote = proto.encodeToByteArray(Backup.serializer(), initial)
                var revision = 1
                val lock = Any()
                Server { exchange ->
                    synchronized(lock) {
                        val current = "\"$revision\""
                        when (exchange.requestMethod) {
                            "GET" -> {
                                exchange.responseHeaders.add("ETag", current)
                                exchange.reply(200, remote)
                            }
                            "PUT" -> if (exchange.ifMatch == current) {
                                remote = checkNotNull(exchange.body)
                                revision++
                                exchange.reply(204)
                            } else {
                                exchange.reply(412)
                            }
                            else -> exchange.reply(204)
                        }
                    }
                }.use { server ->
                    val (first) = service(backend, server.url)
                    val (second) = service(backend, server.url)
                    val winner = if (removalFirst) removal else refresh
                    val delayed = if (removalFirst) refresh else removal
                    assertThrows(Exception::class.java) {
                        sync(first, delayed) {
                            assertNotNull(second.doSync(SyncData(backup = winner)))
                        }
                    }
                    assertEquals(listOf("GET", "GET", "PUT", "PUT"), server.content(backend).map { it.method })
                    val recovered = checkNotNull(sync(first, delayed))
                    val replica = checkNotNull(sync(second, winner))
                    for (copy in listOf(recovered, replica)) {
                        val entry = copy.backupManga.single()
                        assertFalse(entry.favorite)
                        assertEquals(200L, entry.favoriteModifiedAt)
                        assertEquals(11L, entry.version)
                        assertFalse(entry.chapters.single().read || entry.chapters.single().bookmark)
                    }
                    val readded = snapshot(300, true, 12, true)
                    assertNotNull(sync(second, readded))
                    val finalEntry = checkNotNull(sync(first, recovered)).backupManga.single()
                    assertTrue(finalEntry.favorite)
                    assertEquals(300L, finalEntry.favoriteModifiedAt)
                    assertFalse(finalEntry.chapters.single().read || finalEntry.chapters.single().bookmark)
                    synchronized(lock) { assertEquals(6, revision) }
                }
            }
        }
    }

    @Test
    fun `cancelling a blocked body releases the socket after headers without waiting for read timeout`() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            // KMK --> The connection guard runs before sending. Wait until the first byte has been consumed
            // and the client is asking for the remaining 99 bytes, past the loop's cancellation checkpoint.
            val waitingForBody = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder()
                .readTimeout(12, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    val body = response.body
                    val source = object : ForwardingSource(body.source()) {
                        private var consumed = false

                        override fun read(sink: Buffer, byteCount: Long): Long {
                            if (consumed) waitingForBody.complete(Unit)
                            return super.read(sink, byteCount).also { consumed = it > 0 }
                        }
                    }
                    response.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
                }
                .build()
            val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/fixture").build()
            val call = client.newCall(request)
            // KMK <--
            val socketClosed = async(Dispatchers.IO) {
                server.soTimeout = 6000
                server.accept().use { socket ->
                    socket.soTimeout = 6000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nETag: $tag\r\nContent-Length: 100\r\n\r\nx".toByteArray(),
                    )
                    reader.read()
                }
            }
            // KMK -->
            val exchange = async(Dispatchers.IO) { SyncHttpPolicy.pull(call, proto) {} }
            withTimeout(4000) {
                waitingForBody.await()
                assertFalse(exchange.isCompleted)
                exchange.cancelAndJoin()
                assertTrue(call.isCanceled())
                assertEquals(-1, socketClosed.await())
            }
            assertTrue(exchange.isCancelled)
            // KMK <--
        }
    }

    @Test
    fun `cancel after the server accepts the PUT suppresses success and never replays the write`() = runBlocking {
        for (backend in Backend.entries) {
            val accepted = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> exchange.reply(404)
                    "PUT" -> {
                        accepted.complete(Unit)
                        release.await(10, TimeUnit.SECONDS)
                        exchange.reply(201)
                    }
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                val exchange = async(Dispatchers.IO) { service.doSync(SyncData(backup = snapshot)) }
                try {
                    withTimeout(5000) {
                        accepted.await()
                        exchange.cancelAndJoin()
                    }
                } finally {
                    release.countDown()
                }
                assertTrue(exchange.isCancelled)
                assertEquals(backend.createMethods(), server.content(backend).map { it.method })
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
            }
        }
    }

    @Test
    fun `unmarked source credentials stay out of initial and merged uploads`() {
        val source = BackupSourcePreferences(
            "source_7",
            listOf(
                BackupPreference("APIKEY", StringPreferenceValue("synthetic-secret")),
                BackupPreference("APIURL", StringPreferenceValue("synthetic-host")),
                BackupPreference("TokenStore", StringPreferenceValue("""{"access_token":"synthetic-token"}""")),
                BackupPreference("user_id", StringPreferenceValue("42")),
                BackupPreference("expires_in", StringPreferenceValue("3600")),
                BackupPreference("email", StringPreferenceValue("fixture@example.invalid")),
                BackupPreference("password", StringPreferenceValue("synthetic-password")),
                BackupPreference("preferred_language", StringPreferenceValue("ru")),
            ),
        )
        val privateSnapshot = snapshot.copy(backupSourcePreferences = listOf(source))
        for (backend in Backend.entries) {
            Server { exchange -> exchange.reply(if (exchange.requestMethod == "GET") 404 else 204) }.use { server ->
                val (service) = service(backend, server.url)
                assertThrows(IllegalStateException::class.java) { sync(service, privateSnapshot) }
                assertEquals(listOf("GET"), server.content(backend).map { it.method })
            }
            Server { exchange ->
                if (exchange.requestMethod == "GET") {
                    exchange.responseHeaders.add("ETag", tag)
                    exchange.reply(200, proto.encodeToByteArray(Backup.serializer(), privateSnapshot))
                } else {
                    exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                assertNotNull(sync(service))
                val put = server.content(backend).single { it.method == "PUT" }
                val sent = proto.decodeFromByteArray(Backup.serializer(), put.body)
                assertEquals(listOf("preferred_language"), sent.backupSourcePreferences.single().prefs.map { it.key })
            }
        }
    }
    // KMK <--

    @Test
    fun `excluded private keys are rejected before first upload`() {
        for (backend in Backend.entries) {
            Server { exchange -> exchange.reply(if (exchange.requestMethod == "GET") 404 else 204) }.use { server ->
                val (service) = service(backend, server.url)
                val excluded = snapshot.copy(
                    backupPreferences = listOf(
                        BackupPreference("connection_sync_client_api_key", StringPreferenceValue("synthetic-secret")),
                    ),
                )
                assertThrows(IllegalStateException::class.java) { sync(service, excluded) }
                assertEquals(listOf("GET"), server.content(backend).map { it.method })
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("synthetic-secret") })
            }
        }
    }

    @Test
    fun `server retry response does not replay an upload`() {
        for (backend in Backend.entries) {
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> exchange.reply(404)
                    "PUT" -> {
                        exchange.responseHeaders.add("Retry-After", "0")
                        exchange.reply(503)
                    }
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                assertThrows(Exception::class.java) { sync(service) }
                // KMK -->
                assertEquals(backend.createMethods(), server.content(backend).map { it.method })
                // KMK <--
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
            }
        }
    }

    @Test
    fun `selection change after request send does not authorize local apply`() {
        for (backend in Backend.entries) {
            lateinit var selected: InMemoryPreference<Int>
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> exchange.reply(404)
                    "PUT" -> {
                        selected.set(0)
                        exchange.reply(204)
                    }
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service, preference) = service(backend, server.url)
                selected = preference
                assertThrows(IllegalStateException::class.java) { sync(service) }
                // KMK -->
                assertEquals(backend.createMethods(), server.content(backend).map { it.method })
                // KMK <--
                assertFalse(server.seen.any { it.body.toString(Charsets.UTF_8).contains("SYNC_SUCCESS") })
            }
        }
    }

    @Test
    fun `connection generation change rejects an apparently identical selection`() {
        for (backend in Backend.entries) {
            Server { exchange ->
                when (exchange.requestMethod) {
                    "GET" -> exchange.reply(404)
                    "PUT" -> {
                        SyncConnectionGeneration.invalidate()
                        exchange.reply(204)
                    }
                    else -> exchange.reply(204)
                }
            }.use { server ->
                val (service) = service(backend, server.url)
                assertThrows(IllegalStateException::class.java) { sync(service) }
                // KMK -->
                assertEquals(backend.createMethods(), server.content(backend).map { it.method })
                // KMK <--
            }
        }
    }

    @Test
    fun `WebDAV folder retry response does not replay collection creation`() {
        Server { exchange ->
            exchange.responseHeaders.add("Retry-After", "0")
            exchange.reply(503)
        }.use { server ->
            val (service) = service(Backend.WEBDAV, server.url, "fixture")
            assertThrows(Exception::class.java) { sync(service) }
            assertEquals(listOf("MKCOL"), server.seen.map { it.method })
        }
    }

    @Test
    fun `WebDAV folder conflict does not masquerade as successful creation`() {
        Server { exchange -> exchange.reply(409) }.use { server ->
            val (service) = service(Backend.WEBDAV, server.url, "fixture")
            assertThrows(Exception::class.java) { sync(service) }
            assertEquals(listOf("MKCOL"), server.seen.map { it.method })
            assertEquals("/fixture", server.seen.single().path)
        }
    }
}
