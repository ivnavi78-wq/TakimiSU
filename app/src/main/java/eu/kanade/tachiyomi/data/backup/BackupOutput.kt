package eu.kanade.tachiyomi.data.backup

import android.app.Application
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.RemoteException
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream

// KMK -->
internal val Uri.isLocalBackupDocument: Boolean
    get() = scheme == ContentResolver.SCHEME_CONTENT && authority == "com.android.externalstorage.documents"

/**
 * A stable provider reference can take the app down if the provider dies during upload.
 * Keep an unstable client until close, then let the caller verify through a fresh open.
 */
internal fun ContentResolver.openBackupOutput(
    uri: Uri,
    checkCancelled: () -> Unit,
    mode: String = "w",
    idleMillis: Long = 30_000L,
): OutputStream {
    checkCancelled()
    // Local storage supports non-truncating read/write opens. Inspect the actual descriptor
    // before the first byte so a replacement after the empty-document check is preserved.
    val local = uri.scheme == ContentResolver.SCHEME_FILE || uri.isLocalBackupDocument
    val access = if (local) "rw" else mode
    val guard = BackupReadGuard(idleMillis, checkCancelled)
    val signal = CancellationSignal()
    var client: ContentProviderClient? = null
    var asset: AssetFileDescriptor? = null
    try {
        val opened = guard.during(signal::cancel) {
            val document = uri.scheme == ContentResolver.SCHEME_CONTENT &&
                DocumentsContract.isDocumentUri(Injekt.get<Application>(), uri)
            val result = if (document) {
                val provider = acquireUnstableContentProviderClient(uri) ?: throw IOException("Backup provider unavailable")
                client = provider
                provider.openAssetFile(uri, access, signal)
            } else {
                openAssetFileDescriptor(uri, access, signal)
            }
            asset = result
            result ?: throw IOException("Backup output unavailable")
        }
        val descriptor = opened.fileDescriptor
        val stat = Os.fstat(descriptor)
        val type = stat.st_mode
        if (local && (!OsConstants.S_ISREG(type) || stat.st_size != 0L)) {
            throw IOException("Backup destination is not an empty regular file")
        }
        val stream = opened.createOutputStream()
        val pipe = if (OsConstants.S_ISFIFO(type) || OsConstants.S_ISSOCK(type)) {
            arrayOf(
                StructPollfd().also {
                    it.fd = descriptor
                    it.events = OsConstants.POLLOUT.toShort()
                },
            )
        } else {
            null
        }
        return object : OutputStream() {
            private val interrupt = { opened.parcelFileDescriptor.closeWithError("Backup upload interrupted") }
            private var closed = false

            override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
                if (pipe == null) return guard.during(interrupt) { stream.write(bytes, offset, length) }
                // A descriptor closed on another thread need not interrupt a blocking write.
                // Wait for each PIPE_BUF-sized chunk separately so a slow, progressing copy can finish.
                var start = offset
                while (start < offset + length) {
                    val count = minOf(4096, offset + length - start)
                    guard.during(interrupt) {
                        val started = SystemClock.elapsedRealtime()
                        while (true) {
                            checkCancelled()
                            val remaining = idleMillis - (SystemClock.elapsedRealtime() - started)
                            if (remaining <= 0L) throw InterruptedIOException("Backup upload stalled")
                            try {
                                if (Os.poll(pipe, minOf(remaining, 250L).toInt()) > 0) break
                            } catch (error: ErrnoException) {
                                if (error.errno != OsConstants.EINTR) throw IOException(error)
                            }
                        }
                        stream.write(bytes, start, count)
                    }
                    start += count
                }
            }

            override fun flush() = guard.during(interrupt) { stream.flush() }

            override fun close() {
                if (closed) return
                closed = true
                guard.close()
                try {
                    stream.close()
                } finally {
                    client?.close()
                }
            }
        }
    } catch (error: Throwable) {
        guard.close()
        try {
            asset?.close()
        } catch (close: IOException) {
            error.addSuppressed(close)
        } finally {
            client?.close()
        }
        if (error is RemoteException || error is ErrnoException) throw IOException(error)
        throw error
    }
}
// KMK <--
