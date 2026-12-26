package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import com.google.api.services.drive.model.FileList
import java.io.InputStream

/** Apply to both token exchanges and Drive requests. Never log request bodies or credentials. */
internal object DriveHttpPolicy {
    // KMK -->
    val authorizationScopes = listOf(DriveScopes.DRIVE_APPDATA)

    fun requireAppDataGrant(scope: String?) {
        // OAuth permits omission when the granted scopes match the request.
        check(scope == null || DriveScopes.DRIVE_APPDATA in scope.split(' ')) { "Missing Drive application data grant" }
    }

    fun listPage(drive: Drive, name: String, token: String?): FileList {
        // Include files written by both the old and current uploader MIME types.
        val request = drive.files().list()
            .setSpaces("appDataFolder")
            .setQ("name = '$name' and trashed = false")
            .setPageToken(token)
            .setFields("nextPageToken,incompleteSearch,files(id,name,version)")
        val page = request.execute()
        check(request.lastStatusCode == 200 && page.incompleteSearch != true) { "Incomplete Drive file listing" }
        return page
    }

    private fun validator(request: Drive.Files.Get): String {
        val headers = checkNotNull(request.lastResponseHeaders)
        check(request.lastStatusCode == 200 && headers.getHeaderStringValues("Content-Range").isEmpty()) {
            "Incomplete Drive snapshot"
        }
        return DriveRevisionPolicy.requireWriteValidator(
            DriveRevisionPolicy.singleStrongEtag(headers.getHeaderStringValues("ETag")),
        )
    }

    fun <T> readSnapshot(drive: Drive, id: String, decode: (InputStream) -> T): Pair<T, String> {
        val request = drive.files().get(id)
        return request.executeMediaAsInputStream().use { stream ->
            val tag = validator(request)
            decode(stream) to tag
        }
    }

    fun replaceSnapshot(drive: Drive, expected: DriveRevision, etag: String, name: String, content: ByteArrayContent): File {
        val metadata = File().setName(name).setMimeType("application/octet-stream")
        val request = drive.files().update(expected.id, metadata, content).setFields("id,version")
        // The precondition belongs on the media request, not just a resumable session initiation.
        request.mediaHttpUploader.setDirectUploadEnabled(true)
        request.requestHeaders.setIfMatch(DriveRevisionPolicy.requireWriteValidator(etag))
        val saved = request.execute()
        check(saved.id == expected.id && requireNotNull(saved.version) > expected.version) {
            "Drive did not confirm a new revision of the expected file"
        }
        return saved
    }

    fun deleteSnapshot(drive: Drive, expected: DriveRevision, checkConnection: () -> Unit) {
        checkConnection()
        val lookup = drive.files().get(expected.id).setFields("id,version")
        val current = lookup.execute()
        DriveRevisionPolicy.requireUnchanged(expected, DriveRevision(requireNotNull(current.id), requireNotNull(current.version)))
        val request = drive.files().delete(expected.id)
        request.requestHeaders.setIfMatch(validator(lookup))
        checkConnection()
        request.execute()
    }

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
