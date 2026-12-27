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
import java.io.FileDescriptor
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

// KMK -->
/**
 * A cloud provider can return a pipe and then stop writing without closing it.
 * Check readiness before blocking on that pipe. Opening the document can itself stall.
 */
internal fun ContentResolver.openBackupInput(
    uri: Uri,
    checkCancelled: () -> Unit,
    idleMillis: Long = 30_000L,
): InputStream {
    checkCancelled()
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
        return openInputStream(uri) ?: throw IOException("Backup input unavailable")
    }
    val guard = BackupReadGuard(idleMillis, checkCancelled)
    val signal = CancellationSignal()
    var client: ContentProviderClient? = null
    var asset: AssetFileDescriptor? = null
    try {
        val opened = guard.during(signal::cancel) {
            // The resolver's typed "*/*" path can drop the cancellation signal in DocumentsProvider.
            // Keep a provider reference until the stream closes, including for a remote pipe.
            // Ordinary providers also use /document/... and may only implement typed opens.
            val result = if (DocumentsContract.isDocumentUri(Injekt.get<Application>(), uri)) {
                val provider = acquireUnstableContentProviderClient(uri) ?: throw IOException("Backup provider unavailable")
                client = provider
                provider.openAssetFile(uri, "r", signal)
            } else {
                openAssetFileDescriptor(uri, "r", signal)
            }
            asset = result
            result ?: throw IOException("Backup input unavailable")
        }
        val descriptor = opened.fileDescriptor
        val mode = Os.fstat(descriptor).st_mode
        val stream = opened.createInputStream()
        val pipe = OsConstants.S_ISFIFO(mode) || OsConstants.S_ISSOCK(mode)
        val input = if (pipe) BackupPipe(stream, descriptor, checkCancelled, idleMillis) else stream
        if (pipe) guard.close()
        return object : FilterInputStream(input) {
            private val interrupt = stream::close

            override fun read(): Int = if (pipe) input.read() else guard.during(interrupt) { input.read() }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                if (pipe || length == 0) {
                    input.read(buffer, offset, length)
                } else {
                    guard.during(interrupt) {
                        input.read(buffer, offset, length)
                    }
                }

            override fun close() {
                guard.close()
                try {
                    super.close()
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
        if (error is ErrnoException || error is RemoteException) throw IOException(error)
        throw error
    }
}

private class BackupPipe(
    stream: InputStream,
    fd: FileDescriptor,
    private val checkCancelled: () -> Unit,
    private val idleMillis: Long,
) : FilterInputStream(stream) {
    private val descriptors = arrayOf(
        StructPollfd().also {
            it.fd = fd
            it.events = OsConstants.POLLIN.toShort()
        },
    )

    private fun awaitInput() {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            checkCancelled()
            val remaining = idleMillis - (SystemClock.elapsedRealtime() - start)
            if (remaining <= 0L) throw InterruptedIOException("Backup provider stalled")
            try {
                // POLLHUP must still reach read() to return EOF or report a reliable-pipe error.
                if (Os.poll(descriptors, minOf(remaining, 250L).toInt()) > 0) return
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EINTR) throw IOException(error)
            }
        }
    }

    override fun read(): Int {
        awaitInput()
        return super.read()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length > 0) awaitInput()
        return super.read(buffer, offset, length)
    }
}
// KMK <--
