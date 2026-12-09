package eu.kanade.tachiyomi.data.backup

import okio.Buffer
import okio.Source
import java.io.IOException

/**
 * Bound the decoded bytes before allocating a protobuf payload. This is not a
 * bound on protobuf object memory; large-library device testing is still needed.
 */
internal object BoundedBackupPayload {
    const val MAX_BYTES: Long = 128L * 1024L * 1024L

    fun read(
        source: Source,
        maxBytes: Long = MAX_BYTES,
        checkCancelled: () -> Unit = {},
    ): ByteArray {
        require(maxBytes in 1L..Int.MAX_VALUE.toLong())
        val buffer = Buffer()
        while (true) {
            checkCancelled()
            // Read at most one byte beyond the limit to distinguish exact size from overflow.
            val remaining = maxBytes - buffer.size
            val read = source.read(buffer, minOf(8192L, remaining + 1L))
            if (read == -1L) break
            if (read == 0L) throw IOException("Backup stream made no progress")
            if (buffer.size > maxBytes) throw IOException("Backup exceeds decoded size limit")
        }
        checkCancelled()
        if (buffer.size == 0L) throw IOException("Empty backup payload")
        return buffer.readByteArray()
    }

    /** Compare the closed destination against the prepared bytes without another full allocation. */
    fun verifyWritten(source: Source, expected: ByteArray, checkCancelled: () -> Unit = {}) {
        checkEncodedSize(expected)
        val buffer = Buffer()
        var offset = 0
        while (offset < expected.size) {
            checkCancelled()
            val count = source.read(buffer, minOf(8192L, (expected.size - offset).toLong()))
            if (count <= 0L) throw IOException("Incomplete backup readback")
            repeat(count.toInt()) {
                if (buffer.readByte() != expected[offset++]) throw IOException("Backup readback mismatch")
            }
        }
        checkCancelled()
        if (source.read(buffer, 1L) != -1L) throw IOException("Unexpected backup trailing data")
        checkCancelled()
    }

    fun requireExactDecodedPayload(actual: ByteArray, expected: ByteArray) {
        if (!actual.contentEquals(expected)) throw IOException("Backup readback mismatch")
    }

    fun checkEncodedSize(bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_BYTES) {
            throw IOException("Backup payload size outside supported limit")
        }
    }
}
