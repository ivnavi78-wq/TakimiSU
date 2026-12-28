package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.auth.oauth2.Credential
import com.google.api.client.auth.oauth2.TokenResponseException
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeTokenRequest
import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.HttpResponseException
import com.google.api.client.util.Data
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

    /** A partial token response must never replace an existing grant. */
    fun guardedTokenRequest(): HttpRequestInitializer = HttpRequestInitializer { request ->
        guarded().initialize(request)
        request.setResponseInterceptor { response ->
            if (response.isSuccessStatusCode &&
                (response.statusCode != 200 || response.headers.getHeaderStringValues("Content-Range").isNotEmpty())
            ) {
                response.disconnect()
                throw IOException("Incomplete Google Drive token response")
            }
        }
    }

    fun exchangeCode(
        request: GoogleAuthorizationCodeTokenRequest,
        attempt: DriveAuthorizationAttempts.Attempt,
        checkGrant: () -> Unit,
    ): GoogleTokenResponse {
        request.setGrantType("authorization_code")
        request.setRequestInitializer(guardedTokenRequest())
        request.set("code_verifier", attempt.verifier)
        checkGrant()
        val result = request.execute()
        checkGrant()
        return result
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

    /** SDK exceptions include server payloads and the request URL. Retain only the status. */
    private inline fun <T> send(call: () -> T): T = try {
        call()
    } catch (e: HttpResponseException) {
        throw IOException("Google Drive HTTP ${e.statusCode}")
    }

    fun listPage(drive: Drive, name: String, token: String?): FileList {
        // Include files written by both the old and current uploader MIME types.
        val request = drive.files().list()
            .setSpaces("appDataFolder")
            .setQ("name = '$name' and trashed = false")
            .setPageToken(token)
            .setFields("nextPageToken,incompleteSearch,files(id,name,version)")
        val page = send { request.execute() }
        check(completeResponse(request, 200) && page.incompleteSearch != true) { "Incomplete Drive file listing" }
        // Missing and explicit null are distinct from a complete empty collection in the SDK.
        check(page.files != null && !Data.isNull(page.files)) { "Drive did not return a file list" }
        check(page.files.all { it.name == name }) { "Unexpected Drive snapshot name" }
        return page
    }

    /** Do not accept the first page as proof of uniqueness, especially for a destructive operation. */
    fun currentRevision(drive: Drive, name: String, checkConnection: () -> Unit): DriveRevision? {
        var revision: DriveRevision? = null
        var token: String? = null
        val seen = mutableSetOf<String>()
        do {
            checkConnection()
            val page = listPage(drive, name, token)
            checkConnection()
            for (file in page.files) {
                val row = DriveRevision(requireNotNull(file.id), requireNotNull(file.version))
                revision = DriveRevisionPolicy.single(listOfNotNull(revision, row))
            }
            token = page.nextPageToken
            DriveRevisionPolicy.recordNextPageToken(seen, token)
        } while (!token.isNullOrEmpty())
        return revision
    }

    /** Drive permits duplicate names. A creation response alone cannot establish ownership. */
    fun publishSnapshot(
        drive: Drive,
        name: String,
        content: ByteArrayContent,
        expected: DriveRevision?,
        etag: String?,
        checkConnection: () -> Unit,
    ) {
        DriveRevisionPolicy.requireUnchanged(expected, currentRevision(drive, name, checkConnection))
        checkConnection()
        val saved = if (expected == null) {
            check(etag == null)
            createSnapshot(drive, name, content)
        } else {
            replaceSnapshot(drive, expected, checkNotNull(etag), name, content)
        }
        val committed = DriveRevision(requireNotNull(saved.id), requireNotNull(saved.version))
        DriveRevisionPolicy.requireUnchanged(committed, currentRevision(drive, name, checkConnection))
    }

    /** A concurrent creator may have left two equally named archives. Never delete either by guessing. */
    fun deleteUniqueSnapshot(drive: Drive, name: String, checkConnection: () -> Unit): Boolean {
        val expected = currentRevision(drive, name, checkConnection) ?: return false
        deleteSnapshot(drive, expected, checkConnection)
        check(currentRevision(drive, name, checkConnection) == null) { "Drive snapshots remain after deletion" }
        return true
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
        return send { request.executeMediaAsInputStream() }.use { stream ->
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
        val saved = send { request.execute() }
        check(completeResponse(request, 200) && saved.id == expected.id && requireNotNull(saved.version) > expected.version) {
            "Drive did not confirm a new revision of the expected file"
        }
        return saved
    }

    fun deleteSnapshot(drive: Drive, expected: DriveRevision, checkConnection: () -> Unit) {
        checkConnection()
        val lookup = drive.files().get(expected.id).setFields("id,version")
        val current = send { lookup.execute() }
        DriveRevisionPolicy.requireUnchanged(expected, DriveRevision(requireNotNull(current.id), requireNotNull(current.version)))
        val request = drive.files().delete(expected.id)
        request.requestHeaders.setIfMatch(validator(lookup))
        checkConnection()
        send { request.execute() }
        checkConnection()
        check(completeResponse(request, 204)) { "Unconfirmed Drive deletion" }
    }

    /** A single media request avoids a second upload to a server-provided resumable session URL.
     * Concurrent first creates still require checking the resulting listing for duplicate names. */
    fun createSnapshot(drive: Drive, name: String, content: ByteArrayContent): File {
        val metadata = File().setName(name).setMimeType("application/octet-stream").setParents(listOf("appDataFolder"))
        val request = drive.files().create(metadata, content).setFields("id,version")
        request.mediaHttpUploader.setDirectUploadEnabled(true)
        val saved = send { request.execute() }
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
