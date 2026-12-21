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
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

internal object SyncHttpPolicy {
    val freshSnapshot = CacheControl.Builder().noCache().noStore().build()

    /** Even retryOnConnectionFailure(false) does not disable every HTTP follow-up. */
    fun oneShot(body: RequestBody): RequestBody = object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
    }

    // KMK -->
    /** await() owns cancellation until headers arrive. The same call must stay cancellable during a blocked body read. */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun pull(
        call: Call,
        protoBuf: ProtoBuf,
        checkConnection: () -> Unit,
    ): Pair<SyncData?, String> {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        return call.await().use { response ->
            val hook = caller.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { failure ->
                if (failure != null) call.cancel()
            }
            try {
                caller.ensureActive()
                checkConnection()
                if (response.code == 404) return@use null to ""
                check(isCompleteDownload(response)) { "Download failed (HTTP ${response.code})" }
                val etag = checkNotNull(DriveRevisionPolicy.singleStrongEtag(response.headers.values("ETag"))) {
                    "Missing strong ETag"
                }
                val bytes = BoundedBackupPayload.read(response.body.source()) { caller.ensureActive() }
                val backup = protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                caller.ensureActive()
                checkConnection()
                SyncData(backup = backup) to etag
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
