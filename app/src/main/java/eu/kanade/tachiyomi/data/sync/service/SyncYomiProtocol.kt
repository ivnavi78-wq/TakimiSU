package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody

// KMK -->
internal object SyncYomiProtocol {
    const val EMPTY = "seq=0"
    private val revision = Regex(
        """seq=(?:0|[1-9][0-9]{0,18})|uuid=[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}""",
    )

    fun isRevision(tag: String): Boolean = revision.matches(tag)

    /**
     * SyncYomi 1.9.1 ignores If-None-Match on PUT. On a server advertising the deprecated v1 route,
     * an empty v2 merge initializes the account without transmitting our library. Only the subsequent
     * v1 GET can authorize the PUT. Never send a v1 overwrite if initialization is ambiguous.
     */
    suspend fun prepareCreate(
        client: OkHttpClient,
        baseUrl: HttpUrl,
        apiKey: String,
        checkConnection: () -> Unit,
    ): String {
        val caller = currentCoroutineContext()
        fun checkActive() {
            caller.ensureActive()
            checkConnection()
        }
        val headers = Headers.Builder().add("X-API-Token", apiKey).build()
        val content = GET(
            SyncEndpointPolicy.append(baseUrl, listOf("api", "sync", "content")),
            headers,
            SyncHttpPolicy.freshSnapshot,
        )
        checkActive()
        val needsReservation = client.newCall(content).await().use { response ->
            checkActive()
            when {
                response.code == 404 -> {
                    // Older servers have no reservation API. Keep the create-only precondition.
                    if (response.header("Deprecation") == null) return ""
                    true
                }
                // A second client may have reserved the empty profile since the first GET.
                SyncHttpPolicy.isCompleteDownload(response) && response.headers.values("ETag").singleOrNull() == EMPTY -> false
                else -> error("SyncYomi snapshot changed before creation")
            }
        }
        if (needsReservation) {
            // One shared protocol label. Never send an installation ID, user name or device identifier.
            val initialize = POST(
                SyncEndpointPolicy.append(baseUrl, listOf("api", "sync", "v2", "merge")).toString(),
                headers.newBuilder().add("X-Device-ID", "takimisu-v1-bootstrap").build(),
                SyncHttpPolicy.oneShot(byteArrayOf().toRequestBody("application/octet-stream".toMediaType())),
                SyncHttpPolicy.freshSnapshot,
            )
            checkActive()
            client.newCall(initialize).await().use { response ->
                checkActive()
                check(SyncHttpPolicy.isCompleteDownload(response)) { "SyncYomi initialization failed" }
            }
        }

        // A competing client may have committed between either request. Re-read the v1 validator.
        checkActive()
        val reserved = SyncHttpPolicy.readSnapshot(client.newCall(content), SyncHttpPolicy.Protocol.SYNCYOMI, checkConnection) { response, tag ->
            // A transparent gzip response need not carry Content-Length. Check the decoded body itself.
            tag == EMPTY && response.body.source().exhausted()
        }
        check(reserved == true) { "SyncYomi first revision unavailable or already in use" }
        return EMPTY
    }
}
// KMK <--
