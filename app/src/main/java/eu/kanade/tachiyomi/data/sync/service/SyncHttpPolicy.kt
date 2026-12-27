package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal object SyncHttpPolicy {
    val freshSnapshot = CacheControl.Builder().noCache().noStore().build()

    // KMK -->
    /** Even retryOnConnectionFailure(false) does not disable every HTTP follow-up. */
    fun oneShot(body: RequestBody, onWritten: () -> Unit = {}): RequestBody = object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            body.writeTo(sink)
            onWritten()
        }
    }

    suspend fun pull(
        call: Call,
        protoBuf: ProtoBuf,
        checkConnection: () -> Unit,
    ): Pair<SyncData?, String> = readSnapshot(call, checkConnection) { response, tag ->
        val caller = currentCoroutineContext()
        val bytes = BoundedBackupPayload.read(response.body.source()) { caller.ensureActive() }
        val backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        SyncData(backup = backup) to tag
    } ?: (null to "")

    /** Return the rejected HTTP status, or null once the snapshot has been committed. Never replay a PUT. */
    suspend fun uploadFailure(
        client: OkHttpClient,
        request: Request,
        expected: ByteArray,
        checkConnection: () -> Unit,
    ): Int? {
        val caller = currentCoroutineContext()
        val written = AtomicBoolean()
        val body = oneShot(requireNotNull(request.body)) { written.set(true) }
        val upload = client.newCall(request.newBuilder().put(body).build())
        caller.ensureActive()
        checkConnection()
        val response = try {
            upload.await()
        } catch (lost: IOException) {
            caller.ensureActive()
            if (!written.get()) throw lost
            // A server can commit while its reply is lost. Require a fresh, complete snapshot at a new revision.
            val verify = request.newBuilder().get()
                .removeHeader("If-Match")
                .removeHeader("If-None-Match")
                .cacheControl(freshSnapshot)
                .build()
            val committed = readSnapshot(client.newCall(verify), checkConnection) { fresh, tag ->
                if (tag == request.header("If-Match")) return@readSnapshot false
                BoundedBackupPayload.verifyWritten(fresh.body.source(), expected) { caller.ensureActive() }
                true
            }
            if (committed != true) throw lost
            return null
        }
        return response.use {
            caller.ensureActive()
            checkConnection()
            it.code.takeUnless(::isCompletedWrite)
        }
    }

    /** await() owns cancellation until headers arrive. The same call must stay cancellable during a blocked body read. */
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <T : Any> readSnapshot(
        call: Call,
        checkConnection: () -> Unit,
        read: suspend (Response, String) -> T,
    ): T? {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        checkConnection()
        return call.await().use { response ->
            val hook = caller.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { failure ->
                if (failure != null) call.cancel()
            }
            try {
                caller.ensureActive()
                checkConnection()
                if (response.code == 404) return@use null
                check(isCompleteDownload(response)) { "Download failed (HTTP ${response.code})" }
                val etag = checkNotNull(DriveRevisionPolicy.singleStrongEtag(response.headers.values("ETag"))) {
                    "Missing strong ETag"
                }
                val result = read(response, etag)
                caller.ensureActive()
                checkConnection()
                result
            } catch (e: Exception) {
                // call.cancel() wakes blocked socket reads with an IOException.
                caller.ensureActive()
                throw e
            } finally {
                hook.dispose()
            }
        }
    }
    // KMK <--

    /** A partial response is not a complete serialized snapshot. */
    fun isCompleteDownload(response: Response): Boolean =
        response.code == 200 && response.header("Content-Range") == null

    /** Accepted or multi-status responses do not prove the write completed. */
    fun isCompletedWrite(code: Int): Boolean = code == 200 || code == 201 || code == 204

    fun conditionalWrite(headers: Headers.Builder, etag: String): Headers {
        if (etag.isEmpty()) {
            headers.add("If-None-Match", "*")
        } else {
            headers.add("If-Match", DriveRevisionPolicy.requireWriteValidator(etag))
        }
        return headers.build()
    }
}
