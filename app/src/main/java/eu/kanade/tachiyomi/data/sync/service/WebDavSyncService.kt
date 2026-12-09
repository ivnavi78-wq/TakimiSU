package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

class WebDavSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,
    private val protoBuf: ProtoBuf = Injekt.get(),
) : SyncService(context, json, syncPreferences) {

    private class WebDavException(message: String?) : Exception(message)

    private val url: String = syncPreferences.webDavUrl().get().trim()
    private val folder: String = syncPreferences.webDavFolder().get().trim('/')
    private val username: String = syncPreferences.webDavUsername().get().trim()
    private val password: String = syncPreferences.webDavPassword().get()
    private val credentials: String = Credentials.basic(username, password)

    override fun requireCurrentConnection() {
        check(
            syncPreferences.webDavUrl().get().trim() == url &&
                syncPreferences.webDavFolder().get().trim('/') == folder &&
                syncPreferences.webDavUsername().get().trim() == username &&
                syncPreferences.webDavPassword().get() == password,
        ) {
            "WebDAV connection changed; retry required"
        }
    }

    private val baseUrl by lazy { SyncEndpointPolicy.parseBase(url) }
    private val folderSegments by lazy { SyncEndpointPolicy.folderSegments(folder) }

    private fun buildWebDavFileUrl(fileName: String = "backup.proto"): String =
        SyncEndpointPolicy.append(baseUrl, folderSegments + fileName).toString()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .build()
    }

    private fun validateSettings(): Boolean {
        if (runCatching {
                baseUrl
                folderSegments
            }.isFailure
        ) {
            notifier.showSyncError("Invalid WebDAV URL. Please check your settings.")
            return false
        }
        if (username.isBlank() || password.isBlank()) {
            notifier.showSyncError("Username or password cannot be empty.")
            return false
        }
        return true
    }

    private suspend fun ensureFolderExists() {
        if (folder.isEmpty()) return
        if (!validateSettings()) return
        var currentPath = baseUrl
        for (part in folderSegments) {
            currentPath = SyncEndpointPolicy.append(currentPath, listOf(part))
            if (!createSingleFolder(currentPath.toString())) {
                throw WebDavException("Failed to create folder")
            }
        }
    }

    private suspend fun createSingleFolder(folderUrl: String): Boolean {
        val request = Request.Builder()
            .url(folderUrl)
            .method("MKCOL", SyncHttpPolicy.oneShot(byteArrayOf().toRequestBody(null)))
            .header("Authorization", credentials)
            .header("Content-Length", "0")
            .build()

        requireUnchangedSyncSettings()
        currentCoroutineContext().ensureActive()
        return client.newCall(request).await().use { response ->
            currentCoroutineContext().ensureActive()
            requireUnchangedSyncSettings()
            SyncHttpPolicy.isCompletedWrite(response.code) || response.code == 405
        }
    }

    override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? {
        requireUnchangedSyncSettings()
        check(validateSettings()) { "Invalid WebDAV settings" }
        ensureFolderExists()
        val (remoteData, etag) = pullSyncData()
        val finalSyncData = if (remoteData != null) mergeSyncData(syncData, remoteData) else syncData
        pushSyncData(finalSyncData, etag, beforeUpload)
        return finalSyncData.backup
    }

    private suspend fun pullSyncData(): Pair<SyncData?, String> {
        requireUnchangedSyncSettings()
        currentCoroutineContext().ensureActive()
        // Always read the remote snapshot: an earlier upload may not have been applied locally.
        val headers = Headers.Builder().add("Authorization", credentials).build()
        val request = GET(buildWebDavFileUrl(), headers = headers, cache = SyncHttpPolicy.freshSnapshot)
        return client.newCall(request).await().use { response ->
            when {
                response.code == HttpStatus.SC_NOT_FOUND -> Pair(null, "")
                SyncHttpPolicy.isCompleteDownload(response) -> {
                    val etag = DriveRevisionPolicy.singleStrongEtag(response.headers.values("ETag"))
                        ?: throw WebDavException("Missing strong ETag")
                    val caller = currentCoroutineContext()
                    val bytes = BoundedBackupPayload.read(response.body.source()) { caller.ensureActive() }
                    val backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                    Pair(SyncData(backup = backup), etag)
                }
                else -> throw WebDavException("Download failed (HTTP ${response.code})")
            }
        }
    }

    private suspend fun pushSyncData(syncData: SyncData, eTag: String, beforeUpload: suspend () -> Unit) {
        val backup = requireNotNull(syncData.backup)
        validateOutgoingBackup(backup)

        check(validateSettings()) { "Invalid WebDAV settings" }

        val byteArray = protoBuf.encodeToByteArray(Backup.serializer(), backup)
        BoundedBackupPayload.checkEncodedSize(byteArray)
        currentCoroutineContext().ensureActive()

        val body = SyncHttpPolicy.oneShot(byteArray.toRequestBody("application/octet-stream".toMediaType()))
        val headers = SyncHttpPolicy.conditionalWrite(Headers.Builder().add("Authorization", credentials), eTag)

        val requestUrl = buildWebDavFileUrl()
        val request = PUT(requestUrl, headers = headers, body = body, cache = SyncHttpPolicy.freshSnapshot)
        beforeUpload()
        requireUnchangedSyncSettings()
        currentCoroutineContext().ensureActive()
        client.newCall(request).await().use { response ->
            currentCoroutineContext().ensureActive()
            requireUnchangedSyncSettings()
            when {
                SyncHttpPolicy.isCompletedWrite(response.code) -> logcat(LogPriority.DEBUG) { "WebDAV upload completed" }
                response.code == HttpStatus.SC_PRECONDITION_FAILED ->
                    throw WebDavException("Sync conflict (HTTP 412)")
                else -> throw WebDavException("Upload failed (HTTP ${response.code})")
            }
        }
    }
}
