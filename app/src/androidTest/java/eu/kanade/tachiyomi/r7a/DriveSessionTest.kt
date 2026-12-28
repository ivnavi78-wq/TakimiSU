package eu.kanade.tachiyomi.r7a

import android.content.SharedPreferences
import android.net.Uri
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.domain.sync.DriveCredentialStore
import eu.kanade.domain.sync.DriveTokens
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncSecretStore
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.service.DriveAuthorizationAttempts
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// KMK -->
/** Clean emulator only. Use the actual preferences, keystore and callback parser without contacting a provider. */
class DriveSessionTest {
    @Test
    fun accountSwitchAndCallback() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = Injekt.get<SyncPreferences>()
        val service = GoogleDriveService(context)
        val drive = DriveCredentialStore(context)
        val selected = SyncManager.SyncService.GOOGLE_DRIVE.value
        val none = SyncManager.SyncService.NONE.value
        check(!preferences.hasDriveCredentials())
        GoogleDriveService.selectSyncService(preferences, selected)
        drive.write(DriveTokens("fixture-access", "fixture-refresh"))

        val pending = service.captureConnection()
        val grants = DriveAuthorizationAttempts({ 0L }, requestRevision = preferences::requestRevision)
        val attempt = grants.begin(drive.read().refresh)
        val callback = Uri.parse("${GoogleDriveService.REDIRECT_URI}?state=${attempt.state}&code=fixture")
        check(grants.consume(GoogleDriveService.stateFromCallback(callback)) === attempt)
        check(grants.awaitingExchange(attempt))

        // Importing the same service can bypass the UI's epoch and preserve the refresh token.
        preferences.restoreConnection(emptyMap(), selected)
        val restored = service.captureConnection()
        check(restored.epoch == pending.epoch && restored.revision != pending.revision)
        check(!grants.awaitingExchange(attempt))
        check(!grants.complete(attempt) { error("Obsolete grant must never reach token persistence") })
        check(runCatching { service.disconnect(pending) }.exceptionOrNull() is IllegalStateException)
        check(preferences.syncService().get() == selected && drive.read().refresh == "fixture-refresh")

        // An old confirmation must not remove the credentials of the next account either.
        GoogleDriveService.selectSyncService(preferences, none)
        GoogleDriveService.selectSyncService(preferences, selected)
        drive.write(DriveTokens("fixture-next", "fixture-other"))
        check(runCatching { service.disconnect(restored) }.exceptionOrNull() is IllegalStateException)
        check(preferences.syncService().get() == selected && drive.read().refresh == "fixture-other")

        val shared = PreferenceManager.getDefaultSharedPreferences(context)
        disconnectDuringImport(service, shared)
        check(preferences.syncService().get() == SyncManager.SyncService.WEB_DAV.value)
        check(drive.read().refresh == "fixture-other")

        GoogleDriveService.selectSyncService(preferences, selected)
        service.disconnect(service.captureConnection())
        check(!preferences.hasDriveCredentials() && preferences.syncService().get() == none)
    }

    /** Pause a real import at commit, after checking credentials but before publishing the new service. */
    private suspend fun disconnectDuringImport(service: GoogleDriveService, shared: SharedPreferences) = coroutineScope {
        val atCommit = CountDownLatch(1)
        val release = CountDownLatch(1)
        val paused = object : SharedPreferences by shared {
            override fun edit(): SharedPreferences.Editor {
                val editor = shared.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        atCommit.countDown()
                        check(release.await(15, TimeUnit.SECONDS))
                        return editor.commit()
                    }
                }
            }
        }
        val importer = SyncPreferences(Injekt.get<PreferenceStore>(), secretStore = SyncSecretStore(paused))
        val connection = service.captureConnection()
        val restore = async(Dispatchers.IO) {
            importer.restoreConnection(emptyMap(), SyncManager.SyncService.WEB_DAV.value)
        }
        check(atCommit.await(10, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        val disconnect = async(Dispatchers.IO) {
            started.complete(Unit)
            runCatching { service.disconnect(connection) }.exceptionOrNull()
        }
        try {
            withTimeout(5_000L) { started.await() }
            check(withTimeoutOrNull(500L) { disconnect.join() } == null)
        } finally {
            release.countDown()
        }
        withTimeout(10_000L) {
            restore.await()
            check(disconnect.await() is IllegalStateException)
        }
    }
}
// KMK <--
