package eu.kanade.tachiyomi.data.sync.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.api.client.auth.oauth2.TokenResponseException
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeTokenRequest
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential
import com.google.api.client.googleapis.auth.oauth2.GoogleTokenResponse
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.source
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class GoogleDriveSyncService(context: Context, json: Json, syncPreferences: SyncPreferences) : SyncService(
    context,
    json,
    syncPreferences,
) {
    constructor(context: Context) : this(
        context,
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        },
        Injekt.get<SyncPreferences>(),
    )

    enum class DeleteSyncDataStatus {
        NOT_INITIALIZED,
        NO_FILES,
        SUCCESS,
        ERROR,
    }

    private val appName = context.stringResource(MR.strings.app_name)

    private val remoteFileName = "${appName}_sync.proto.gz"

    private val googleDriveService = GoogleDriveService(context)

    private val protoBuf: ProtoBuf = Injekt.get()

    private data class RemoteSnapshot(val data: SyncData, val revision: DriveRevision, val etag: String?)

    override suspend fun doSync(syncData: SyncData): Backup? {
        googleDriveService.refreshToken()
        return withIOContext {
            val drive = googleDriveService.driveService
                ?: throw IOException("Google Drive not signed in")
            val remote = pullSyncData(drive)
            val merged = if (remote != null) mergeSyncData(syncData, remote.data) else syncData
            pushSyncData(drive, merged, remote)
            merged.backup
        }
    }

    private fun currentRevision(drive: Drive): DriveRevision? =
        DriveRevisionPolicy.single(getAppDataFileList(drive).map {
            DriveRevision(requireNotNull(it.id), requireNotNull(it.version))
        })

    private suspend fun pullSyncData(drive: Drive): RemoteSnapshot? {
        val caller = currentCoroutineContext()
        val revision = currentRevision(drive) ?: return null
        try {
            val request = drive.files().get(revision.id)
            val backup = request.executeMediaAsInputStream().use { input ->
                GZIPInputStream(input).use { gzip ->
                    val bytes = BoundedBackupPayload.read(gzip.source()) { caller.ensureActive() }
                    protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                }
            }
            caller.ensureActive()
            val etag = request.lastResponseHeaders?.etag?.takeIf { DriveRevisionPolicy.isStrongEtag(it) }
            // Reject a read that crossed a visible remote revision change.
            DriveRevisionPolicy.requireUnchanged(revision, currentRevision(drive))
            return RemoteSnapshot(SyncData(backup = backup), revision, etag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Failed to download sync data", e)
        }
    }

    private suspend fun pushSyncData(drive: Drive, syncData: SyncData, remote: RemoteSnapshot?) {
        val caller = currentCoroutineContext()
        val bytes = protoBuf.encodeToByteArray(Backup.serializer(), requireNotNull(syncData.backup))
        BoundedBackupPayload.checkEncodedSize(bytes)
        // No producer coroutine or pipe: a failed upload cannot strand a writer.
        // Compressed payload stays in process memory, not in a plaintext cache file.
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { gzip ->
            var offset = 0
            while (offset < bytes.size) {
                caller.ensureActive()
                val length = minOf(8192, bytes.size - offset)
                gzip.write(bytes, offset, length)
                offset += length
            }
        }
        val mediaContent = ByteArrayContent("application/octet-stream", compressed.toByteArray())
        caller.ensureActive()
        DriveRevisionPolicy.requireUnchanged(remote?.revision, currentRevision(drive))
        caller.ensureActive()

        val metadata = File().apply {
            name = remoteFileName
            mimeType = "application/octet-stream"
            appProperties = mapOf("deviceId" to syncData.deviceId)
        }
        val uploaded = if (remote != null) {
            val request = drive.files().update(remote.revision.id, metadata, mediaContent)
                .setFields("id,version")
            // Direct upload sends the precondition with the write, rather than
            // only at resumable session initiation. Live server CAS is unverified.
            request.mediaHttpUploader.isDirectUploadEnabled = true
            remote.etag?.let { request.requestHeaders.setIfMatch(it) }
            request.execute()
        } else {
            metadata.parents = listOf("appDataFolder")
            drive.files().create(metadata, mediaContent)
                .setFields("id,version")
                .execute()
        }
        caller.ensureActive()
        // A simultaneous create can still create duplicate names; fail closed.
        val actual = currentRevision(drive)
        DriveRevisionPolicy.requireUnchanged(
            DriveRevision(requireNotNull(uploaded.id), requireNotNull(uploaded.version)),
            actual,
        )
        logcat(LogPriority.DEBUG) { "Google Drive upload completed" }
    }

    private fun getAppDataFileList(drive: Drive): MutableList<File> {
        // Include files written by both the old and current uploader MIME types.
        val query = "name = '$remoteFileName' and trashed = false"
        val files = mutableListOf<File>()
        var pageToken: String? = null
        do {
            val result = drive.files().list()
                .setSpaces("appDataFolder")
                .setQ(query)
                .setPageToken(pageToken)
                .setFields("nextPageToken, files(id, name, version, appProperties)")
                .execute()
            files.addAll(result.files.orEmpty())
            pageToken = result.nextPageToken
        } while (!pageToken.isNullOrEmpty())
        return files
    }

    suspend fun deleteSyncDataFromGoogleDrive(): DeleteSyncDataStatus {
        val drive = googleDriveService.driveService

        if (drive == null) {
            logcat(LogPriority.ERROR) { "Google Drive service not initialized" }
            return DeleteSyncDataStatus.NOT_INITIALIZED
        }
        googleDriveService.refreshToken()

        return withIOContext {
            try {
                val appDataFileList = getAppDataFileList(drive)

                if (appDataFileList.isEmpty()) {
                    this@GoogleDriveSyncService
                        .logcat(LogPriority.DEBUG) { "No sync data file found in appData folder of Google Drive" }
                    DeleteSyncDataStatus.NO_FILES
                } else {
                    for (file in appDataFileList) {
                        drive.files().delete(file.id).execute()
                        this@GoogleDriveSyncService.logcat(
                            LogPriority.DEBUG,
                        ) { "Deleted sync data file in appData folder of Google Drive" }
                    }
                    DeleteSyncDataStatus.SUCCESS
                }
            } catch (e: Exception) {
                this@GoogleDriveSyncService.logcat(LogPriority.ERROR, throwable = e) {
                    "Error occurred while interacting with Google Drive"
                }
                DeleteSyncDataStatus.ERROR
            }
        }
    }
}

class GoogleDriveService(private val context: Context) {
    var driveService: Drive? = null
    companion object {
        const val REDIRECT_URI = "eu.kanade.google.oauth:/oauth2redirect"
    }
    private val syncPreferences = Injekt.get<SyncPreferences>()

    init {
        initGoogleDriveService()
    }

    /**
     * Initializes the Google Drive service by obtaining the access token and refresh token from the SyncPreferences
     * and setting up the service using the obtained tokens.
     */
    private fun initGoogleDriveService() {
        val accessToken = syncPreferences.googleDriveAccessToken().get()
        val refreshToken = syncPreferences.googleDriveRefreshToken().get()

        if (accessToken == "" || refreshToken == "") {
            driveService = null
            return
        }

        setupGoogleDriveService(accessToken, refreshToken)
    }

    /**
     * Launches an Intent to open the user's default browser for Google Drive sign-in.
     * The Intent carries the authorization URL, which prompts the user to sign in
     * and grant the application permission to access their Google Drive account.
     * @return An Intent configured to launch a browser for Google Drive OAuth sign-in.
     */
    fun getSignInIntent(): Intent {
        val authorizationUrl = generateAuthorizationUrl()

        return Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse(authorizationUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Generates the authorization URL required for the user to grant the application
     * permission to access their Google Drive account.
     * Sets the approval prompt to "force" to ensure that the user is always prompted to grant access,
     * even if they have previously granted access.
     * @return The authorization URL.
     */
    private fun generateAuthorizationUrl(): String {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val flow = GoogleAuthorizationCodeFlow.Builder(
            NetHttpTransport(),
            jsonFactory,
            secrets,
            listOf(DriveScopes.DRIVE_FILE, DriveScopes.DRIVE_APPDATA),
        ).setAccessType("offline").build()

        return flow.newAuthorizationUrl()
            .setRedirectUri(REDIRECT_URI)
            .setApprovalPrompt("force")
            .build()
    }
    internal suspend fun refreshToken() = withIOContext {
        val refreshToken = syncPreferences.googleDriveRefreshToken().get()

        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .build()

        if (refreshToken == "") {
            throw Exception(context.stringResource(SYMR.strings.google_drive_not_signed_in))
        }

        credential.refreshToken = refreshToken

        try {
            credential.refreshToken()
            val newAccessToken = credential.accessToken
            // Save the new access token
            syncPreferences.googleDriveAccessToken().set(newAccessToken)
            setupGoogleDriveService(newAccessToken, credential.refreshToken)
        } catch (e: TokenResponseException) {
            if (e.details.error == "invalid_grant") {
                // The refresh token is invalid, prompt the user to sign in again
                this@GoogleDriveService.logcat(LogPriority.ERROR, throwable = e) {
                    "Refresh token is invalid, prompt user to sign in again"
                }
                throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
            } else {
                // Token refresh failed; handle this situation
                this@GoogleDriveService.logcat(LogPriority.ERROR) { "Failed to refresh access token ${e.message}" }
                this@GoogleDriveService.logcat(LogPriority.ERROR) { "Google Drive sync will be disabled" }
                throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
            }
        } catch (e: IOException) {
            // Token refresh failed; handle this situation
            this@GoogleDriveService.logcat(LogPriority.ERROR, throwable = e) { "Failed to refresh access token" }
            this@GoogleDriveService.logcat(LogPriority.ERROR) { "Google Drive sync will be disabled" }
            throw e.message?.let { Exception(it, e) } ?: Exception("Unknown error", e)
        }
    }

    /**
     * Sets up the Google Drive service using the provided access token and refresh token.
     * @param accessToken The access token obtained from the SyncPreferences.
     * @param refreshToken The refresh token obtained from the SyncPreferences.
     */
    private fun setupGoogleDriveService(accessToken: String, refreshToken: String) {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .build()

        credential.accessToken = accessToken
        credential.refreshToken = refreshToken

        driveService = Drive.Builder(
            NetHttpTransport(),
            jsonFactory,
            credential,
        ).setApplicationName(context.stringResource(MR.strings.app_name))
            .build()
    }

    /**
     * Handles the authorization code returned after the user has granted the application permission to access their
     * Google Drive account.
     * It obtains the access token and refresh token using the authorization code, saves the tokens to the
     * SyncPreferences, sets up the Google Drive service using the obtained tokens, and initializes the service.
     * @param authorizationCode The authorization code obtained from the OAuthCallbackServer.
     * @param activity The current activity.
     * @param onSuccess A callback function to be called on successful authorization.
     * @param onFailure A callback function to be called on authorization failure.
     */
    fun handleAuthorizationCode(
        authorizationCode: String,
        activity: Activity,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = GoogleClientSecrets.load(
            jsonFactory,
            context.assets.open("client_secrets.json").reader(),
        )

        val tokenResponse: GoogleTokenResponse = GoogleAuthorizationCodeTokenRequest(
            NetHttpTransport(),
            jsonFactory,
            secrets.installed.clientId,
            secrets.installed.clientSecret,
            authorizationCode,
            REDIRECT_URI,
        ).setGrantType("authorization_code").execute()

        try {
            // Save the access token and refresh token
            val accessToken = tokenResponse.accessToken
            val refreshToken = tokenResponse.refreshToken

            // Save the tokens to SyncPreferences
            syncPreferences.googleDriveAccessToken().set(accessToken)
            syncPreferences.googleDriveRefreshToken().set(refreshToken)

            setupGoogleDriveService(accessToken, refreshToken)
            initGoogleDriveService()

            activity.runOnUiThread {
                onSuccess()
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e) { "Failed to handle authorization code" }
            activity.runOnUiThread {
                onFailure(e.localizedMessage ?: "Unknown error")
            }
        }
    }
}
