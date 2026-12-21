package eu.kanade.tachiyomi.data.backup

import android.content.ContentResolver
import android.net.Uri
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

// KMK -->
/**
 * A cloud provider can return a pipe and then stop writing without closing it.
 * Check readiness before blocking on that pipe. Regular files keep the direct read path.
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
    val asset = openAssetFileDescriptor(uri, "r") ?: throw IOException("Backup input unavailable")
    try {
        val descriptor = asset.fileDescriptor
        val mode = Os.fstat(descriptor).st_mode
        val stream = asset.createInputStream()
        return if (OsConstants.S_ISFIFO(mode) || OsConstants.S_ISSOCK(mode)) {
            BackupPipe(stream, descriptor, checkCancelled, idleMillis)
        } else {
            stream
        }
    } catch (error: Throwable) {
        asset.close()
        if (error is ErrnoException) throw IOException(error)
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
