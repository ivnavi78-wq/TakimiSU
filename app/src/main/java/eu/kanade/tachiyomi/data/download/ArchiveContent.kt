package eu.kanade.tachiyomi.data.download

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.security.MessageDigest

// KMK -->
/** Only for the rare rename of an already downloaded CBZ. Never index a whole folder here. */
internal suspend fun archiveDigest(length: Long, open: () -> InputStream): String? {
    if (length <= 0) return null
    val context = currentCoroutineContext()
    context.ensureActive()
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    open().use { stream ->
        var remaining = length
        while (remaining > 0) {
            context.ensureActive()
            val read = stream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (read <= 0) return null
            remaining -= read
            digest.update(buffer, 0, read)
        }
        context.ensureActive()
        if (stream.read() != -1) return null
    }
    return digest.digest().toHexString()
}
// KMK <--
