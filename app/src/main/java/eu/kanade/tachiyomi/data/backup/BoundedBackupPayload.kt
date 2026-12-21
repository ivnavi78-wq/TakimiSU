package eu.kanade.tachiyomi.data.backup

import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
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

    // KMK -->
    /** Only for a private, uncompressed restore file sized through the same open descriptor. */
    fun readStaged(source: BufferedSource, size: Long, checkCancelled: () -> Unit): ByteArray {
        val bytes = readStagedSegment(source, size, checkCancelled)
        if (!source.exhausted()) throw IOException("Unexpected staged backup trailing data")
        checkCancelled()
        return bytes
    }

    /** Caller bounds this segment against the remaining bytes on the same private file descriptor. */
    fun readStagedSegment(source: BufferedSource, size: Long, checkCancelled: () -> Unit): ByteArray {
        checkCancelled()
        if (size !in 1L..MAX_BYTES) throw IOException("Invalid staged backup size")
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            checkCancelled()
            val count = source.read(bytes, offset, minOf(8192, bytes.size - offset))
            if (count <= 0) throw IOException("Incomplete staged backup")
            offset += count
        }
        checkCancelled()
        return bytes
    }
    // KMK <--

    /** Bound the accumulated protobuf fragments before accepting another segment. */
    fun appendEncoded(buffer: Buffer, bytes: ByteArray) {
        if (bytes.size.toLong() > MAX_BYTES - buffer.size) {
            throw IOException("Backup exceeds encoded size limit")
        }
        buffer.write(bytes)
    }

    /** Feed compression/output in bounded chunks and observe cancellation between writes. */
    fun write(sink: BufferedSink, bytes: ByteArray, checkCancelled: () -> Unit = {}) {
        checkEncodedSize(bytes)
        var offset = 0
        while (offset < bytes.size) {
            checkCancelled()
            val count = minOf(8192, bytes.size - offset)
            sink.write(bytes, offset, count)
            offset += count
        }
        checkCancelled()
    }

    /** Compare the closed destination against the prepared bytes without another full allocation. */
    fun verifyWritten(source: Source, expected: ByteArray, checkCancelled: () -> Unit = {}) {
        checkEncodedSize(expected)
        val buffer = Buffer()
        val chunk = ByteArray(8192)
        var offset = 0
        while (offset < expected.size) {
            checkCancelled()
            val count = source.read(buffer, minOf(chunk.size.toLong(), (expected.size - offset).toLong()))
            if (count <= 0L) throw IOException("Incomplete backup readback")
            val size = count.toInt()
            // KMK -->
            // A provider may return a range spanning several Okio segments.
            var copied = 0
            while (copied < size) {
                val part = buffer.read(chunk, copied, size - copied)
                if (part <= 0) throw IOException("Incomplete backup readback")
                copied += part
            }
            // KMK <--
            if (!chunk.regionEquals(0, expected, offset, size)) throw IOException("Backup readback mismatch")
            offset += size
        }
        checkCancelled()
        if (source.read(buffer, 1L) != -1L) throw IOException("Unexpected backup trailing data")
        checkCancelled()
    }

    private fun ByteArray.regionEquals(start: Int, other: ByteArray, otherStart: Int, length: Int): Boolean {
        for (index in 0 until length) {
            if (this[start + index] != other[otherStart + index]) return false
        }
        return true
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
