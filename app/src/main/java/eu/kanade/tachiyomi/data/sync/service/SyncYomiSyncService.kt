package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SyncYomiSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,

    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(context, json, syncPreferences) {

    // KMK -->
    companion object {
        private val client by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
    // KMK <--

    // Keep one endpoint and credential for the entire exchange, including events.
    private val host = syncPreferences.clientHost().get().trimEnd('/')
    private val apiKey = syncPreferences.clientAPIKey().get()
    private val baseUrl by lazy { SyncEndpointPolicy.parseBase(host) }

    private fun endpoint(name: String): String =
        SyncEndpointPolicy.append(baseUrl, listOf("api", "sync", name)).toString()

    override fun requireCurrentConnection() {
        check(
            syncPreferences.clientHost().get().trimEnd('/') == host &&
                syncPreferences.clientAPIKey().get() == apiKey,
        ) {
            "SyncYomi connection changed; retry required"
        }
    }

    private class SyncYomiException(message: String?) : Exception(message)

    @Serializable
    private data class SyncEvent(
        val event: SyncEventStatus,
        @SerialName("device_name")
        val deviceName: String? = null,
        val message: String? = null,
    )

    @Serializable
    private enum class SyncEventStatus {
        SYNC_STARTED,
        SYNC_SUCCESS,
        SYNC_FAILED,
        SYNC_ERROR,
        SYNC_CANCELLED,
    }

    override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? {
        requireUnchangedSyncSettings()
        check(apiKey.isNotBlank()) { "Missing SyncYomi API key" }
        endpoint("content") // Validate before sending an event or credentials.
        reportSyncEvent(SyncEventStatus.SYNC_STARTED)
        try {
            val (remoteData, etag) = pullSyncData()
            val merged = if (remoteData != null) mergeSyncData(syncData, remoteData) else syncData
            if (!pushSyncData(merged, etag, beforeUpload)) {
                throw SyncYomiException("Sync upload failed or conflicted")
            }
            // This event describes the server exchange, not local restore completion.
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
            currentCoroutineContext().ensureActive()
            requireUnchangedSyncSettings()
            return merged.backup
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, "Sync exchange failed")
            throw e
        }
    }

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        requireUnchangedSyncSettings()
        currentCoroutineContext().ensureActive()
        val headers = Headers.Builder().add("X-API-Token", apiKey).build()
        // A successful upload does not prove local restoration completed.
        return client.newCall(GET(endpoint("content"), headers = headers, cache = SyncHttpPolicy.freshSnapshot)).await().use { response ->
            when {
                response.code == HttpStatus.SC_NOT_FOUND -> Pair(null, "")
                SyncHttpPolicy.isCompleteDownload(response) -> {
                    val etag = DriveRevisionPolicy.singleStrongEtag(response.headers.values("ETag"))
                        ?: throw SyncYomiException("Missing strong ETag")
                    val caller = currentCoroutineContext()
                    val bytes = BoundedBackupPayload.read(response.body.source()) { caller.ensureActive() }
                    Pair(SyncData(backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)), etag)
                }
                else -> throw SyncYomiException("Download failed (HTTP ${response.code})")
            }
        }
    }

    /**
     * Return true if update success
     */
    private suspend fun pushSyncData(syncData: SyncData, eTag: String, beforeUpload: suspend () -> Unit): Boolean {
        val backup = requireNotNull(syncData.backup)
        validateOutgoingBackup(backup)

        val uploadUrl = endpoint("content")

        val headers = SyncHttpPolicy.conditionalWrite(Headers.Builder().add("X-API-Token", apiKey), eTag)

        val byteArray = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        if (byteArray.isEmpty()) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }
        BoundedBackupPayload.checkEncodedSize(byteArray)
        currentCoroutineContext().ensureActive()
        val body = SyncHttpPolicy.oneShot(byteArray.toRequestBody("application/octet-stream".toMediaType()))

        val uploadRequest = PUT(
            url = uploadUrl,
            headers = headers,
            body = body,
            cache = SyncHttpPolicy.freshSnapshot,
        )

        beforeUpload()
        requireUnchangedSyncSettings()
        currentCoroutineContext().ensureActive()
        client.newCall(uploadRequest).await()
            // KMK -->
            .use { response ->
                // KMK <--
                currentCoroutineContext().ensureActive()
                requireUnchangedSyncSettings()
                if (SyncHttpPolicy.isCompletedWrite(response.code)) {
                    logcat(LogPriority.DEBUG) { "SyncYomi sync completed" }
                    return true
                } else if (response.code == HttpStatus.SC_PRECONDITION_FAILED) {
                    // other clients updated remote data, will try next time
                    logcat(LogPriority.DEBUG) { "SyncYomi sync failed with 412" }
                    return false
                } else {
                    logcat(LogPriority.ERROR) { "Sync upload failed (HTTP ${response.code})" }
                    return false
                }
            }
    }

    private suspend fun reportSyncEvent(event: SyncEventStatus, message: String? = null) {
        kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            try {
                val url = endpoint("event")

                val headersBuilder = Headers.Builder().add("X-API-Token", apiKey)
                val headers = headersBuilder.build()

                val bodyObj = SyncEvent(
                    event = event,
                    deviceName = null,
                    message = message,
                )

                val jsonBody = json.encodeToString(SyncEvent.serializer(), bodyObj)
                val requestBody = SyncHttpPolicy.oneShot(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))

                val request = POST(
                    url = url,
                    headers = headers,
                    body = requestBody,
                    cache = SyncHttpPolicy.freshSnapshot,
                )

                requireUnchangedSyncSettings()
                currentCoroutineContext().ensureActive()
                client.newCall(request).await().close()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.WARN) { "Failed to report sync event" }
            }
        }
    }
}
