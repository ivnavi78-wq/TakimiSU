package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

// KMK -->
/**
 * The download worker is serialized. Never reuse an APK path handed to a notification:
 * an old pending intent must not expose a new, incomplete or unverified download.
 */
internal suspend fun deliverAppUpdate(
    cacheDir: File,
    scheduled: Boolean,
    download: suspend (File) -> Unit,
    verify: suspend (File) -> Unit,
    notifyReady: (File) -> Unit,
    requestConfirmation: suspend (File) -> Unit,
) {
    val directory = File(cacheDir, "app-updates")
    check(directory.isDirectory || directory.mkdirs()) { "Update cache unavailable" }
    directory.listFiles()?.filter { it.name.startsWith("update-") && it.extension == "apk" }?.forEach { it.delete() }
    val file = File.createTempFile("update-", ".apk", directory)
    var retained = false
    try {
        download(file)
        currentCoroutineContext().ensureActive()
        check(file.isFile && file.length() > 0L) { "Downloaded APK is empty or missing" }
        verify(file)
        currentCoroutineContext().ensureActive()
        if (scheduled) {
            notifyReady(file)
            retained = true
        } else {
            requestConfirmation(file)
        }
    } finally {
        if (!retained) file.delete()
    }
}
// KMK <--
