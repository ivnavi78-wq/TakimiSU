package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.services.drive.Drive
import com.google.api.services.drive.model.File

/** Apply to both token exchanges and Drive requests. Never log request bodies or credentials. */
internal object DriveHttpPolicy {
    // KMK -->
    /** A single media request avoids a second upload to a server-provided resumable session URL.
     * Concurrent first creates still require checking the resulting listing for duplicate names. */
    fun createSnapshot(drive: Drive, name: String, content: ByteArrayContent): File {
        val metadata = File().setName(name).setMimeType("application/octet-stream").setParents(listOf("appDataFolder"))
        val request = drive.files().create(metadata, content).setFields("id,version")
        request.mediaHttpUploader.setDirectUploadEnabled(true)
        return request.execute()
    }
    // KMK <--

    fun guarded(delegate: HttpRequestInitializer? = null): HttpRequestInitializer =
        HttpRequestInitializer { request ->
            delegate?.initialize(request)
            request.setNumberOfRetries(0)
            request.setFollowRedirects(false)
            request.setLoggingEnabled(false)
            request.setCurlLoggingEnabled(false)
        }
}
