package eu.kanade.tachiyomi.data.backup

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.buffer
import okio.sink
import okio.source
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// KMK -->
/** For a fresh CreateDocument result only. Never truncate an existing report or backup on retry. */
internal suspend fun writeNewDocument(
    resolver: ContentResolver,
    uri: Uri,
    payload: ByteArray,
    checkPermission: () -> Unit = {},
) {
    val caller = currentCoroutineContext()
    writeVerifiedDocument(
        payload,
        read = { resolver.openInputStream(uri) ?: throw IOException("Document input unavailable") },
        write = { resolver.openOutputStream(uri, "wt") ?: throw IOException("Document output unavailable") },
        checkActive = {
            caller.ensureActive()
            checkPermission()
        },
    )
}

private class ConsentWithdrawn : IOException()

/** An expired diagnostics session must not publish a success message. Coroutine cancellation still propagates. */
internal suspend fun writeDiagnosticDocument(
    resolver: ContentResolver,
    uri: Uri,
    payload: ByteArray,
    hasConsent: () -> Boolean,
): Boolean = try {
    writeNewDocument(resolver, uri, payload) {
        if (!hasConsent()) throw ConsentWithdrawn()
    }
    true
} catch (_: ConsentWithdrawn) {
    false
}

internal fun writeVerifiedDocument(
    payload: ByteArray,
    read: () -> InputStream,
    write: () -> OutputStream,
    checkActive: () -> Unit,
) {
    checkActive()
    BoundedBackupPayload.checkEncodedSize(payload)
    read().use { if (it.read() != -1) throw IOException("Document is not empty") }
    checkActive()
    write().sink().buffer().use { BoundedBackupPayload.write(it, payload, checkActive) }
    checkActive()
    read().source().use { BoundedBackupPayload.verifyWritten(it, payload, checkActive) }
    checkActive()
}
// KMK <--
