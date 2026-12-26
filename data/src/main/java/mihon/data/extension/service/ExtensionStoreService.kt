package mihon.data.extension.service

import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.model.BaseNetworkExtensionStore
import mihon.data.extension.model.NetworkExtensionStore
import mihon.data.extension.model.NetworkLegacyExtension
import mihon.data.extension.model.NetworkLegacyExtensionRepo
import mihon.data.extension.model.toAvailableExtensions
import mihon.domain.extension.model.ChangedExtensionStore
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.ExtensionStoreChangedException
import mihon.domain.extension.model.NO_SIGNING_KEY
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import okio.BufferedSource
import okio.buffer
import okio.gzip
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

class ExtensionStoreService(
    private val network: NetworkHelper,
    private val json: Json,
    private val protoBuf: ProtoBuf,
) {
    // KMK -->
    suspend fun fetch(indexUrl: String, disabledRepos: Set<String> = emptySet()): Result<ExtensionStore> {
        val seen = mutableSetOf<String>()
        var url = indexUrl
        try {
            while (true) {
                check(url !in disabledRepos) { "Extension store disabled" }
                check(seen.size < 5 && seen.add(url)) { "Invalid extension store forwarding chain" }
                val (resolved, store) = fetchMetadata(url, disabledRepos)
                val next = (store as? NetworkLegacyExtensionRepo)?.indexV2
                if (next == null) return Result.success(store.toExtensionStore(resolved))
                url = next
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Report the original failure to the caller, without copying the URL to logcat.
            return Result.failure(e)
        }
    }

    // Inspect redirects before OkHttp can connect to an opted-out destination. Fragments never reach the server.
    private suspend fun fetchPage(url: String, disabledRepos: Set<String>): Response {
        val client = network.client
        if (disabledRepos.isEmpty()) return client.newCall(GET(url)).awaitSuccess()

        fun HttpUrl.endpoint() = newBuilder().fragment(null).username("").password("").build()

        val blocked = disabledRepos.mapNotNullTo(mutableSetOf()) { it.toHttpUrlOrNull()?.endpoint() }
        val transport = client.newBuilder().followRedirects(false).build()
        // Redirects share the original call timeout even though each hop now uses a separate Call.
        val deadline = client.callTimeoutMillis.takeIf { it > 0 }?.let {
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(it.toLong())
        }
        val seen = mutableSetOf<HttpUrl>()
        var target = url.toHttpUrl()
        while (true) {
            val endpoint = target.endpoint()
            check(endpoint !in blocked) { "Extension store disabled" }
            check(seen.size <= 20 && seen.add(endpoint)) { "Invalid extension store redirect chain" }
            val call = transport.newCall(GET(target))
            if (deadline != null) call.timeout().deadlineNanoTime(deadline)
            val response = call.await()
            if (response.isSuccessful) return response
            target = response.use {
                if (!it.isRedirect || !client.followRedirects) throw HttpException(it.code)
                val next = it.header("Location")?.let(it.request.url::resolve) ?: throw HttpException(it.code)
                if (next.scheme != target.scheme && !client.followSslRedirects) throw HttpException(it.code)
                next
            }
        }
    }

    private suspend fun fetchMetadata(indexUrl: String, disabledRepos: Set<String>): Pair<String, BaseNetworkExtensionStore> {
        var updatedIndexUrl: String = indexUrl
        val store = fetchPage(updatedIndexUrl, disabledRepos).use { response ->
            val source = response.body.source().decompressIfGzipped()
            val networkStore = when (source.peek().readByte()) {
                // "[..."
                0x5B.toByte() -> run {
                    if (!indexUrl.endsWith("/index.min.json")) {
                        throw IllegalArgumentException("Provided legacy store url is not valid")
                    }
                    updatedIndexUrl = indexUrl.replace("/index.min.json", "/repo.json")
                    check(updatedIndexUrl !in disabledRepos) { "Extension store disabled" }
                    fetchPage(updatedIndexUrl, disabledRepos).use {
                        json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(it.body.source())
                    }
                }
                // "{..."
                0x7B.toByte() -> try {
                    json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(source.peek())
                    // KMK -->
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // KMK <--
                    json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                }
                else -> protoBuf.decodeFromByteArray<NetworkExtensionStore>(source.readByteArray())
            }
            updatedIndexUrl to networkStore
        }
        return store
    }

    suspend fun getExtensions(store: ExtensionStore, disabledRepos: Set<String>): Result<List<Extension.Available>> {
        return try {
            val endpoint = store.extensionListUrl ?: if (store.isLegacy) {
                store.indexUrl.removeSuffix("/repo.json") + "/index.min.json"
            } else {
                store.indexUrl
            }
            check(store.indexUrl !in disabledRepos && endpoint !in disabledRepos) { "Extension store disabled" }
            // KMK <--
            val extensions = if (store.extensionListUrl != null) {
                // KMK -->
                fetchPage(endpoint, disabledRepos).use { response ->
                    val source = response.body.source().decompressIfGzipped()
                    // KMK <--
                    when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore.ExtensionList>(source)
                        else -> protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(
                            source.readByteArray(),
                        )
                    }
                        .toAvailableExtensions(store)
                }
            } else if (!store.isLegacy) {
                // KMK -->
                fetchPage(endpoint, disabledRepos).use { response ->
                    val source = response.body.source().decompressIfGzipped()
                    // KMK <--
                    when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                        else -> protoBuf.decodeFromByteArray<NetworkExtensionStore>(source.readByteArray())
                    }
                        // KMK -->
                        // The extensions are listed under the saved store's signing key, so only accept
                        // them if the index is still signed by that key. Otherwise the URL serves another
                        // store now, and a refresh of the store decides what to do with it.
                        .also { fetched ->
                            if (store.signingKey != NO_SIGNING_KEY && fetched.signingKey != store.signingKey) {
                                throw ExtensionStoreChangedException(
                                    ChangedExtensionStore(store, servedName = fetched.name),
                                )
                            }
                        }
                        // KMK <--
                        .extensionList!!
                        .toAvailableExtensions(store)
                }
            } else {
                val storeBaseUrl = store.indexUrl.removeSuffix("/repo.json")
                // KMK -->
                fetchPage(endpoint, disabledRepos).use { response ->
                    val source = response.body.source()
                    // KMK <--
                    json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                        .map { it.toAvailableExtension(store, storeBaseUrl) }
                }
            }
            Result.success(extensions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            try {
                peeked.readShort().toInt() == 0x1f8b
            } catch (_: Exception) {
                false
            }
        }

        return if (isGzip) gzip().buffer() else this
    }
}
