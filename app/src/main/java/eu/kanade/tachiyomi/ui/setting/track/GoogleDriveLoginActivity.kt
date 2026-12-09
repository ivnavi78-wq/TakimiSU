package eu.kanade.tachiyomi.ui.setting.track

import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GoogleDriveLoginActivity : BaseOAuthLoginActivity() {
    private val googleDriveService = Injekt.get<GoogleDriveService>()
    override fun handleResult(uri: Uri) {
        lifecycleScope.launchIO {
            // Validate and consume the entire callback in the service. Never display
            // arbitrary provider error text, authorization codes, or state values.
            googleDriveService.handleAuthorizationCode(
                uri,
                this@GoogleDriveLoginActivity,
                onSuccess = {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this@GoogleDriveLoginActivity,
                            stringResource(SYMR.strings.google_drive_login_success),
                            Toast.LENGTH_LONG,
                        ).show()
                        returnToSettings()
                    }
                },
                onFailure = { error ->
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this@GoogleDriveLoginActivity,
                            stringResource(SYMR.strings.google_drive_login_failed, error),
                            Toast.LENGTH_LONG,
                        ).show()
                        returnToSettings()
                    }
                },
            )
        }
    }
}
