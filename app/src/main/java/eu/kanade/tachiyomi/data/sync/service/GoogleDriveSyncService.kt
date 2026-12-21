package eu.kanade.tachiyomi.data.sync.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.IOException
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

    private val expectedConnectionEpoch = GoogleDriveService.currentConnectionEpoch()
    private val expectedRefreshToken = syncPreferences.googleDriveRefreshToken().get()
    private val googleDriveService = GoogleDriveService(context)

    override fun requireCurrentConnection() {
        check(
            syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value &&
                syncPreferences.googleDriveRefreshToken().get() == expectedRefreshToken &&
                GoogleDriveService.currentConnectionEpoch() == expectedConnectionEpoch,
        ) {
            "Google Drive authorization changed; retry required"
        }
    }

    private val protoBuf: ProtoBuf = Injekt.get()

    private data class RemoteSnapshot(val data: SyncData, val revision: DriveRevision, val etag: String?)

    override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? {
        requireUnchangedSyncSettings()
        googleDriveService.refreshToken(expectedRefreshToken, expectedConnectionEpoch)
        requireUnchangedSyncSettings()
        return withIOContext {
            val drive = googleDriveService.driveService
                ?: throw IOException("Google Drive not signed in")
            val remote = pullSyncData(drive)
            val merged = if (remote != null) mergeSyncData(syncData, remote.data) else syncData
            pushSyncData(drive, merged, remote, beforeUpload)
            merged.backup
        }
    }

    private suspend fun currentRevision(drive: Drive): DriveRevision? =
        DriveRevisionPolicy.single(
            getAppDataFileList(drive).map {
                DriveRevision(requireNotNull(it.id), requireNotNull(it.version))
            },
        )

    private suspend fun pullSyncData(drive: Drive): RemoteSnapshot? {
        val caller = currentCoroutineContext()
        val revision = currentRevision(drive) ?: return null
        try {
            requireUnchangedSyncSettings()
            caller.ensureActive()
            val request = drive.files().get(revision.id)
            val backup = request.executeMediaAsInputStream().use { input ->
                GZIPInputStream(input).use { gzip ->
                    val bytes = BoundedBackupPayload.read(gzip.source()) { caller.ensureActive() }
                    protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
                }
            }
            caller.ensureActive()
            val etag = request.lastResponseHeaders?.getETag()?.takeIf { DriveRevisionPolicy.isStrongEtag(it) }
            // Reject a read that crossed a visible remote revision change.
            DriveRevisionPolicy.requireUnchanged(revision, currentRevision(drive))
            return RemoteSnapshot(SyncData(backup = backup), revision, etag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Failed to download sync data", e)
        }
    }

    private suspend fun pushSyncData(drive: Drive, syncData: SyncData, remote: RemoteSnapshot?, beforeUpload: suspend () -> Unit) {
        val caller = currentCoroutineContext()
        val writeValidator = remote?.let { DriveRevisionPolicy.requireWriteValidator(it.etag) }
        val backup = requireNotNull(syncData.backup)
        validateOutgoingBackup(backup)
        val bytes = protoBuf.encodeToByteArray(Backup.serializer(), backup)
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

        beforeUpload()
        DriveRevisionPolicy.requireUnchanged(remote?.revision, currentRevision(drive))
        requireUnchangedSyncSettings()
        caller.ensureActive()
        val uploaded = if (remote != null) {
            // KMK --> No account or installation identifier in file metadata.
            val metadata = File().setName(remoteFileName).setMimeType("application/octet-stream")
            val request = drive.files().update(remote.revision.id, metadata, mediaContent)
                // KMK <--
                .setFields("id,version")
            // Direct upload sends the precondition with the write, rather than
            // only at resumable session initiation. Live server CAS is unverified.
            request.mediaHttpUploader.setDirectUploadEnabled(true)
            request.requestHeaders.setIfMatch(checkNotNull(writeValidator))
            request.execute()
        } else {
            // KMK -->
            DriveHttpPolicy.createSnapshot(drive, remoteFileName, mediaContent)
            // KMK <--
        }
        caller.ensureActive()
        requireUnchangedSyncSettings()
        // A simultaneous create can still create duplicate names; fail closed.
        val actual = currentRevision(drive)
        DriveRevisionPolicy.requireUnchanged(
            DriveRevision(requireNotNull(uploaded.id), requireNotNull(uploaded.version)),
            actual,
        )
        logcat(LogPriority.DEBUG) { "Google Drive upload completed" }
    }

    private suspend fun getAppDataFileList(drive: Drive): MutableList<File> {
        // Include files written by both the old and current uploader MIME types.
        val query = "name = '$remoteFileName' and trashed = false"
        val files = mutableListOf<File>()
        var pageToken: String? = null
        val seenPageTokens = mutableSetOf<String>()
        do {
            currentCoroutineContext().ensureActive()
            requireCurrentConnection()
            val result = drive.files().list()
                .setSpaces("appDataFolder")
                .setQ(query)
                .setPageToken(pageToken)
                .setFields("nextPageToken, files(id, name, version)")
                .execute()
            files.addAll(result.files.orEmpty())
            pageToken = result.nextPageToken
            DriveRevisionPolicy.recordNextPageToken(seenPageTokens, pageToken)
        } while (!pageToken.isNullOrEmpty())
        currentCoroutineContext().ensureActive()
        requireCurrentConnection()
        return files
    }

    suspend fun deleteSyncDataFromGoogleDrive(): DeleteSyncDataStatus {
        if (expectedRefreshToken.isBlank()) return DeleteSyncDataStatus.NOT_INITIALIZED
        // Do not race a local sync with explicit deletion of its remote data.
        if (!RestoreMutationGate.mutex.tryLock()) return DeleteSyncDataStatus.ERROR
        try {
            requireCurrentConnection()
            googleDriveService.refreshToken(expectedRefreshToken, expectedConnectionEpoch)
            requireCurrentConnection()
            return withIOContext {
                val drive = googleDriveService.driveService ?: return@withIOContext DeleteSyncDataStatus.NOT_INITIALIZED
                val files = getAppDataFileList(drive)
                if (files.isEmpty()) return@withIOContext DeleteSyncDataStatus.NO_FILES
                for (file in files) {
                    currentCoroutineContext().ensureActive()
                    requireCurrentConnection()
                    drive.files().delete(file.id).execute()
                }
                currentCoroutineContext().ensureActive()
                requireCurrentConnection()
                DeleteSyncDataStatus.SUCCESS
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.ERROR) { "Unable to delete remote sync data" }
            return DeleteSyncDataStatus.ERROR
        } finally {
            RestoreMutationGate.mutex.unlock()
        }
    }
}

internal class DriveSignInLaunchFailure(val stage: String) : IllegalStateException(stage)

class GoogleDriveService(private val context: Context) {
    @Volatile
    var driveService: Drive? = null
        private set

    companion object {
        const val REDIRECT_URI = "eu.kanade.google.oauth:/oauth2redirect"
        private val authorizationAttempts = DriveAuthorizationAttempts(SystemClock::elapsedRealtime)

        // KMK --> The exported activity accepts the scheme. Only the registered callback may consume an attempt.
        internal fun stateFromCallback(callback: Uri): String? {
            if (!callback.isHierarchical || callback.scheme != "eu.kanade.google.oauth" ||
                callback.authority != null || callback.encodedPath != "/oauth2redirect" || callback.fragment != null
            ) {
                return null
            }
            return callback.getQueryParameters("state").singleOrNull()?.takeIf { it.isNotBlank() }
        }
        // KMK <--

        internal fun currentConnectionEpoch(): Long = authorizationAttempts.connectionEpoch()

        internal fun selectSyncService(preferences: SyncPreferences, value: Int) {
            synchronized(authorizationAttempts) {
                if (preferences.syncService().get() != value) {
                    authorizationAttempts.invalidate()
                    preferences.syncService().set(value)
                }
            }
        }
    }
    private val syncPreferences = Injekt.get<SyncPreferences>()

    // A client is created only after a successful explicit refresh or login.

    /** Local disconnect only: no remote deletion or provider-wide revocation. */
    internal suspend fun disconnect(expectedEpoch: Long) = withIOContext {
        synchronized(authorizationAttempts) {
            check(
                currentConnectionEpoch() == expectedEpoch &&
                    syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value,
            ) {
                "Google Drive authorization changed"
            }
            authorizationAttempts.invalidate()
            driveService = null
            syncPreferences.clearGoogleDriveTokens()
            syncPreferences.syncService().set(SyncManager.SyncService.NONE.value)
            // Finish the scheduling change before the settings composition disappears.
            SyncDataJob.setupTask(context, prefInterval = 0)
        }
    }

    /**
     * Launches an Intent to open the user's default browser for Google Drive sign-in.
     * The Intent carries the authorization URL, which prompts the user to sign in
     * and grant the application permission to access their Google Drive account.
     * If the browser cannot be opened, discard only the attempt created by this call.
     */
    fun launchSignIn(launch: (Intent) -> Unit) {
        val attempt = synchronized(authorizationAttempts) {
            check(syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value) {
                "Google Drive is not the selected sync service"
            }
            authorizationAttempts.begin(syncPreferences.googleDriveRefreshToken().get())
        }
        try {
            val authorizationUrl = try {
                generateAuthorizationUrl(attempt)
            } catch (_: java.io.FileNotFoundException) {
                throw DriveSignInLaunchFailure("В APK отсутствует конфигурация OAuth Google Drive")
            } catch (_: Exception) {
                throw DriveSignInLaunchFailure("Некорректная конфигурация OAuth Google Drive")
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse(authorizationUrl)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                launch(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                throw DriveSignInLaunchFailure("Не найден браузер для входа в Google Drive")
            }
        } catch (e: Exception) {
            authorizationAttempts.discard(attempt)
            throw e
        }
    }

    /**
     * Generates the authorization URL required for the user to grant the application
     * permission to access their Google Drive account.
     * Sets the approval prompt to "force" to ensure that the user is always prompted to grant access,
     * even if they have previously granted access.
     * @return The authorization URL.
     */
    private fun generateAuthorizationUrl(attempt: DriveAuthorizationAttempts.Attempt): String {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = context.assets.open("client_secrets.json").reader().use {
            GoogleClientSecrets.load(jsonFactory, it)
        }

        val flow = GoogleAuthorizationCodeFlow.Builder(
            NetHttpTransport(),
            jsonFactory,
            secrets,
            listOf(DriveScopes.DRIVE_FILE, DriveScopes.DRIVE_APPDATA),
        ).setAccessType("offline").build()

        return flow.newAuthorizationUrl()
            .setRedirectUri(REDIRECT_URI)
            .setApprovalPrompt("force")
            .setState(attempt.state)
            .apply {
                set("code_challenge", attempt.challenge)
                set("code_challenge_method", "S256")
            }
            .build()
    }
    internal suspend fun refreshToken(
        expectedRefreshToken: String = syncPreferences.googleDriveRefreshToken().get(),
        expectedEpoch: Long = currentConnectionEpoch(),
    ) = withIOContext {
        val refreshToken = expectedRefreshToken
        check(
            syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value &&
                syncPreferences.googleDriveRefreshToken().get() == refreshToken &&
                currentConnectionEpoch() == expectedEpoch,
        ) {
            "Google Drive authorization changed before refresh"
        }

        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = context.assets.open("client_secrets.json").reader().use {
            GoogleClientSecrets.load(jsonFactory, it)
        }

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .apply { setRequestInitializer(DriveHttpPolicy.guarded()) }
            .build()

        if (refreshToken == "") {
            throw Exception(context.stringResource(SYMR.strings.google_drive_not_signed_in))
        }

        credential.refreshToken = refreshToken

        try {
            if (!credential.refreshToken()) throw IOException("Google Drive token refresh failed")
            val newAccessToken = credential.accessToken?.takeIf { it.isNotBlank() }
                ?: throw IOException("Google Drive token refresh returned no access token")
            val updatedRefreshToken = credential.refreshToken?.takeIf { it.isNotBlank() } ?: refreshToken
            val updatedDrive = buildGoogleDriveService(newAccessToken)
            val caller = currentCoroutineContext()
            caller.ensureActive()
            // Serialize credential publication against a completed interactive login.
            // No network request is performed under this monitor.
            synchronized(authorizationAttempts) {
                caller.ensureActive()
                check(
                    syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value &&
                        syncPreferences.googleDriveRefreshToken().get() == refreshToken &&
                        currentConnectionEpoch() == expectedEpoch,
                ) {
                    "Google Drive authorization changed during refresh"
                }
                persistTokens(newAccessToken, updatedRefreshToken)
                if (updatedRefreshToken != refreshToken) authorizationAttempts.invalidate()
                driveService = updatedDrive
            }
        } catch (e: TokenResponseException) {
            if (e.details?.error == "invalid_grant") {
                logcat(LogPriority.ERROR) { "Google Drive authorization expired" }
                throw IOException("Google Drive authorization expired")
            }
            logcat(LogPriority.ERROR) { "Google Drive token refresh failed" }
            throw IOException("Google Drive token refresh failed")
        } catch (_: IOException) {
            logcat(LogPriority.ERROR) { "Google Drive token refresh failed" }
            throw IOException("Google Drive token refresh failed")
        }
    }

    /**
     * Creates an access-token-only Drive client; refresh is explicitly coordinated.
     * @param accessToken The access token obtained from the SyncPreferences.
     */
    private fun persistTokens(accessToken: String, refreshToken: String) {
        syncPreferences.persistGoogleDriveTokens(accessToken, refreshToken)
    }

    private fun buildGoogleDriveService(accessToken: String): Drive {
        val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
        val secrets = context.assets.open("client_secrets.json").reader().use {
            GoogleClientSecrets.load(jsonFactory, it)
        }

        val credential = GoogleCredential.Builder()
            .setJsonFactory(jsonFactory)
            .setTransport(NetHttpTransport())
            .setClientSecrets(secrets)
            .apply { setRequestInitializer(DriveHttpPolicy.guarded()) }
            .build()

        // All sync and deletion operations explicitly refresh before use.
        // Do not let an old Drive client automatically refresh after an account change.
        credential.accessToken = accessToken

        return Drive.Builder(
            NetHttpTransport(),
            jsonFactory,
            DriveHttpPolicy.guarded(credential),
        ).setApplicationName(context.stringResource(MR.strings.app_name))
            .build()
    }

    /**
     * Handles the authorization code returned after the user has granted the application permission to access their
     * Google Drive account.
     * It obtains the access token and refresh token using the authorization code, saves the tokens to the
     * SyncPreferences, sets up the Google Drive service using the obtained tokens, and initializes the service.
     * @param callback The complete callback URI, including the state and authorization result.
     * @param activity The current activity.
     * @param onSuccess A callback function to be called on successful authorization.
     * @param onFailure A callback function to be called on authorization failure.
     */
    suspend fun handleAuthorizationCode(
        callback: Uri,
        activity: Activity,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        var claimedAttempt: DriveAuthorizationAttempts.Attempt? = null
        var failureStage = "Проверка ответа Google"
        try {
            // KMK -->
            val state = requireNotNull(stateFromCallback(callback)) { "Invalid OAuth callback" }
            failureStage = "Проверка сессии входа"
            // KMK <--
            val attempt = checkNotNull(authorizationAttempts.consume(state)) { "Unrecognized or expired authorization attempt" }
            claimedAttempt = attempt
            failureStage = "Разрешение доступа"
            require(callback.getQueryParameters("error").isEmpty()) { "Authorization declined" }
            val authorizationCode = requireNotNull(callback.getQueryParameters("code").singleOrNull())
            require(authorizationCode.isNotBlank()) { "Missing authorization code" }
            check(
                syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value &&
                    syncPreferences.googleDriveRefreshToken().get() == attempt.previousRefreshToken,
            ) {
                "Authorization configuration changed"
            }
            failureStage = "Настройка OAuth"
            val jsonFactory: GsonFactory = GsonFactory.getDefaultInstance()
            val secrets = context.assets.open("client_secrets.json").reader().use {
                GoogleClientSecrets.load(jsonFactory, it)
            }

            failureStage = "Обмен кода на токен"
            val tokenResponse: GoogleTokenResponse = GoogleAuthorizationCodeTokenRequest(
                NetHttpTransport(),
                jsonFactory,
                secrets.installed.clientId,
                secrets.installed.clientSecret,
                authorizationCode,
                REDIRECT_URI,
            ).apply {
                setGrantType("authorization_code")
                setRequestInitializer(DriveHttpPolicy.guarded())
                set("code_verifier", attempt.verifier)
            }.execute()

            failureStage = "Получение токенов"
            // Save the access token and refresh token
            val accessToken = requireNotNull(tokenResponse.accessToken).also { require(it.isNotBlank()) }
            val refreshToken = requireNotNull(tokenResponse.refreshToken).also { require(it.isNotBlank()) }

            failureStage = "Сохранение подключения"
            val updatedDrive = buildGoogleDriveService(accessToken)
            val caller = currentCoroutineContext()
            caller.ensureActive()
            check(
                authorizationAttempts.complete(attempt) {
                    caller.ensureActive()
                    check(
                        syncPreferences.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value &&
                            syncPreferences.googleDriveRefreshToken().get() == attempt.previousRefreshToken,
                    ) {
                        "Authorization configuration changed"
                    }
                    // KMK -->
                    syncPreferences.invalidateQueuedSync()
                    // KMK <--
                    persistTokens(accessToken, refreshToken)
                    authorizationAttempts.invalidate()
                    driveService = updatedDrive
                },
            ) { "Authorization attempt superseded" }

            // KMK -->
            // The service selection alone no longer schedules work before the first sign-in.
            SyncDataJob.setupTask(context)
            // KMK <--
            activity.runOnUiThread {
                onSuccess()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = (e as? TokenResponseException)?.statusCode?.takeIf { it in 100..599 }
            val category = eu.kanade.tachiyomi.util.crashCategory(e)
            val detail = if (code != null) "HTTP $code" else category
            logcat(LogPriority.ERROR) { "Google Drive authorization failed at $failureStage ($detail)" }
            activity.runOnUiThread {
                onFailure("$failureStage ($detail)")
            }
        } finally {
            claimedAttempt?.let(authorizationAttempts::discard)
        }
    }
}
