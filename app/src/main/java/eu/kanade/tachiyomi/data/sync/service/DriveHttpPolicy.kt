package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.auth.oauth2.Credential
import com.google.api.client.auth.oauth2.TokenResponseException
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveRequest
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import com.google.api.services.drive.model.FileList
import java.io.IOException
import java.io.InputStream

/** Apply to both token exchanges and Drive requests. Never log request bodies or credentials. */
internal object DriveHttpPolicy {
    // KMK -->
    val authorizationScopes = listOf(DriveScopes.DRIVE_APPDATA)

    fun requireAppDataGrant(scope: String?) {
        // OAuth permits omission when the granted scopes match the request.
        check(scope == null || DriveScopes.DRIVE_APPDATA in scope.split(' ')) { "Missing Drive application data grant" }
    }

    /** SDK errors may contain the full response. Do not propagate their body or cause into task diagnostics. */
    fun refreshAccess(credential: Credential): String {
        val refreshed = try {
            credential.refreshToken()
        } catch (failure: TokenResponseException) {
            if (failure.details?.error == "invalid_grant") throw IOException("Google Drive authorization expired")
            false
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!refreshed) throw IOException("Google Drive token refresh failed")
        return credential.accessToken?.takeIf { it.isNotBlank() }
            ?: throw IOException("Google Drive token refresh returned no access token")
    }

    fun listPage(drive: Drive, name: String, token: String?): FileList {
        // Include files written by both the old and current uploader MIME types.
        val request = drive.files().list()
            .setSpaces("appDataFolder")
            .setQ("name = '$name' and trashed = false")
            .setPageToken(token)
            .setFields("nextPageToken,incompleteSearch,files(id,name,version)")
        val page = request.execute()
        check(completeResponse(request, 200) && page.incompleteSearch != true) { "Incomplete Drive file listing" }
        return page
    }

    private fun completeResponse(request: DriveRequest<*>, vararg statuses: Int): Boolean =
        request.lastStatusCode in statuses && checkNotNull(request.lastResponseHeaders).getHeaderStringValues("Content-Range").isEmpty()

    private fun validator(request: Drive.Files.Get): String {
        val headers = checkNotNull(request.lastResponseHeaders)
        check(completeResponse(request, 200)) {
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
        check(completeResponse(request, 200) && saved.id == expected.id && requireNotNull(saved.version) > expected.version) {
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
        checkConnection()
        check(completeResponse(request, 204)) { "Unconfirmed Drive deletion" }
    }

    /** A single media request avoids a second upload to a server-provided resumable session URL.
     * Concurrent first creates still require checking the resulting listing for duplicate names. */
    fun createSnapshot(drive: Drive, name: String, content: ByteArrayContent): File {
        val metadata = File().setName(name).setMimeType("application/octet-stream").setParents(listOf("appDataFolder"))
        val request = drive.files().create(metadata, content).setFields("id,version")
        request.mediaHttpUploader.setDirectUploadEnabled(true)
        val saved = request.execute()
        check(completeResponse(request, 200, 201) && !saved.id.isNullOrBlank() && requireNotNull(saved.version) > 0L) {
            "Unconfirmed Drive creation"
        }
        return saved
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
