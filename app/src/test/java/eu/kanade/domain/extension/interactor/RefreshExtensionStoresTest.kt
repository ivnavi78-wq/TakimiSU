package eu.kanade.domain.extension.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.network.NetworkHelper
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ChangedExtensionStore
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.ExtensionStoresRefresh
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

class RefreshExtensionStoresTest {

    private val disabledRepos = InMemoryPreference<Set<String>>("disabled_repos", null, emptySet())
    private val sourcePreferences = mockk<SourcePreferences> {
        every { disabledRepos() } returns this@RefreshExtensionStoresTest.disabledRepos
    }
    private val updateExtensionStores = mockk<UpdateExtensionStores>()
    private val refreshExtensionStores = RefreshExtensionStores(updateExtensionStores, sourcePreferences)

    // KMK -->
    @Test
    fun `a rename that has already completed preserves the opt out`() = runBlocking<Unit> {
        disabledRepos.set(setOf(KEI_OLD, OTHER))
        coEvery { updateExtensionStores(setOf(KEI_OLD, OTHER)) } returns ExtensionStoresRefresh(renamed = mapOf(KEI_OLD to KEI_NEW))

        refreshExtensionStores() shouldBe emptyList()
        disabledRepos.get() shouldBe setOf(KEI_NEW, OTHER)
    }

    @Test
    fun `reports changed stores only if they are enabled`() = runBlocking<Unit> {
        disabledRepos.set(setOf(OTHER))
        val enabled = ChangedExtensionStore(store(YU), servedName = "Keiyoushi")
        val disabled = ChangedExtensionStore(store(OTHER), servedName = "Someone else")
        coEvery { updateExtensionStores(setOf(OTHER)) } returns ExtensionStoresRefresh(changed = listOf(enabled, disabled))

        refreshExtensionStores() shouldContainExactly listOf(enabled)
        disabledRepos.get() shouldBe setOf(OTHER)
    }

    @Test
    fun `disabled metadata and list destinations never start a request`() = runBlocking<Unit> {
        val calls = mutableListOf<String>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            synchronized(calls) { calls.add(request.url.toString()) }
            val body = if (request.url.encodedPath.endsWith("index.min.json")) {
                "[]"
            } else if (request.url.toString() == KEI_NEW) {
                """{"index_v2":null,"meta":{"name":"Allowed","shortName":null,"website":"$YU","signingKeyFingerprint":"key"}}"""
            } else {
                """{"index_v2":"$OTHER","meta":{"name":"Demo","shortName":"D","website":"$YU","signingKeyFingerprint":"key"}}"""
            }
            Response.Builder().request(request).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body(body.toResponseBody()).build()
        }.build()
        val network = mockk<NetworkHelper> { every { client } returns transport }
        val service = ExtensionStoreService(network, Json, ProtoBuf)
        val blocked = setOf(OTHER, KEI_OLD)
        service.fetch(OTHER, blocked).isFailure shouldBe true
        service.getExtensions(store(OTHER), blocked).isFailure shouldBe true
        service.getExtensions(store(YU).copy(extensionListUrl = OTHER), blocked).isFailure shouldBe true
        calls.isEmpty() shouldBe true
        service.fetch(YU, blocked).isFailure shouldBe true
        calls shouldContainExactly listOf(YU)
        val legacy = KEI_OLD.replace("repo.json", "index.min.json")
        service.fetch(legacy, blocked).isFailure shouldBe true
        calls shouldContainExactly listOf(YU, legacy)
        service.fetch(OTHER).isFailure shouldBe true
        calls shouldContainExactly listOf(YU, legacy, OTHER)
        service.fetch(KEI_NEW, blocked).getOrThrow().name shouldBe "Allowed"
        calls shouldContainExactly listOf(YU, legacy, OTHER, KEI_NEW)
    }

    @Test
    fun `redirects respect disabled stores for metadata and lists and allow normal moves`() = runBlocking<Unit> {
        val calls = CopyOnWriteArrayList<String>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.url.encodedPath
                    calls += path
                    val location = when (path) {
                        "/entry" -> "hop"
                        "/hop" -> "/disabled#ignored"
                        "/list" -> "/disabled"
                        "/move" -> "/allowed"
                        else -> null
                    }
                    return if (location != null) {
                        MockResponse.Builder().code(307).addHeader("Location", location).build()
                    } else {
                        MockResponse.Builder()
                            .body("""{"index_v2":null,"meta":{"name":"Allowed","shortName":null,"website":"$YU","signingKeyFingerprint":"key"}}""")
                            .build()
                    }
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val root = "http://127.0.0.1:${server.port}"
            val blocked = setOf("$root/disabled")
            val transport = OkHttpClient()
            val network = mockk<NetworkHelper> { every { client } returns transport }
            val service = ExtensionStoreService(network, Json, ProtoBuf)
            service.fetch("$root/entry", blocked).isFailure shouldBe true
            service.getExtensions(store("$root/store").copy(extensionListUrl = "$root/list"), blocked).isFailure shouldBe true
            service.fetch("$root/move", blocked).getOrThrow().name shouldBe "Allowed"
            calls shouldContainExactly listOf("/entry", "/hop", "/list", "/move", "/allowed")
        }
    }
    // KMK <--

    private fun store(indexUrl: String) = ExtensionStore(
        indexUrl = indexUrl,
        name = indexUrl,
        badgeLabel = indexUrl,
        signingKey = "key",
        contact = ExtensionStore.Contact(website = indexUrl, discord = null),
        isLegacy = false,
        extensionListUrl = null,
    )

    private companion object {
        const val KEI_OLD = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/repo.json"
        const val KEI_NEW = "https://github.com/keiyoushi/extensions/raw/repo/index.pb"
        const val YU = "https://github.com/yuzono/manga-repo/raw/repo/index.pb"
        const val OTHER = "https://example.org/index.pb"
    }
}
