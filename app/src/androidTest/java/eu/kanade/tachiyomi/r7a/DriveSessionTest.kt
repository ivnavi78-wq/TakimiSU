package eu.kanade.tachiyomi.r7a

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.domain.sync.DriveCredentialStore
import eu.kanade.domain.sync.DriveTokens
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.service.DriveAuthorizationAttempts
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import kotlinx.coroutines.runBlocking
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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

        service.disconnect(service.captureConnection())
        check(!preferences.hasDriveCredentials() && preferences.syncService().get() == none)
    }
}
// KMK <--
