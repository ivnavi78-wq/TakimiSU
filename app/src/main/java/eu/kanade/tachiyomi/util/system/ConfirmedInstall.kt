package eu.kanade.tachiyomi.util.system

import android.content.pm.PackageInstaller

// KMK -->
/** Both the reader and extension updates must wait for Android's confirmation. */
internal fun confirmedInstallParams() = PackageInstaller.SessionParams(
    PackageInstaller.SessionParams.MODE_FULL_INSTALL,
).apply {
    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
}
// KMK <--
