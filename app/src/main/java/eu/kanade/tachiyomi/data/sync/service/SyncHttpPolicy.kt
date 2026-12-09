package eu.kanade.tachiyomi.data.sync.service

import okhttp3.CacheControl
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
