package eu.kanade.tachiyomi.data.backup

import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSource
import okio.Sink
import okio.Source
import okio.buffer
import okio.gzip
import java.io.IOException

// KMK -->
/** Keep only compressed segments between snapshot creation and provider readback. */
internal class PreparedBackupArchive {
    private val compressed = Buffer()
    private var missingTrailerBytes = 0L
    private var decodedSize = 0
    private val fragmentSizes = mutableListOf<Int>()

    suspend fun <T> encode(checkCancelled: () -> Unit, block: suspend ((ByteArray) -> Unit) -> T): T =
        (compressed as Sink).gzip().buffer().use { sink ->
            block { fragment ->
                if (fragment.size > BoundedBackupPayload.MAX_BYTES - decodedSize) {
                    throw IOException("Backup exceeds encoded size limit")
                }
                var offset = 0
                while (offset < fragment.size) {
                    checkCancelled()
                    val count = minOf(8192, fragment.size - offset)
                    sink.write(fragment, offset, count)
                    offset += count
                }
                decodedSize += fragment.size
                if (fragment.isNotEmpty()) fragmentSizes.add(fragment.size)
            }.also {
                checkCancelled()
                if (decodedSize == 0) throw IOException("Empty backup payload")
            }
        }

    fun writeTo(sink: BufferedSink, checkCancelled: () -> Unit) {
        val remaining = Buffer().also { compressed.copyTo(it) }
        while (remaining.size > 0L) {
            checkCancelled()
            sink.write(remaining, minOf(8192L, remaining.size))
        }
        checkCancelled()
    }

    /**
     * Every emitted fragment is a complete native protobuf envelope. Keep only its length.
     * The callback must not publish data before the final gzip trailer and EOF checks succeed.
     */
    fun verifyFragments(source: Source, checkCancelled: () -> Unit, inspect: (ByteArray) -> Unit) {
        // Preserve the prepared segments until readback ends. clone() shares the immutable bytes.
        val expected = compressed.clone()
        missingTrailerBytes = 0L
        val verifying = object : ForwardingSource(source) {
            override fun close() {
                try {
                    super.close()
                } catch (failure: Exception) {
                    // use() suppresses close errors behind the short-read exception. That EOF is not reliable.
                    missingTrailerBytes = 0L
                    throw failure
                }
            }

            override fun read(sink: Buffer, byteCount: Long): Long {
                checkCancelled()
                val offset = sink.size
                val count = super.read(sink, byteCount)
                if (count == 0L && byteCount > 0L) throw IOException("Backup readback made no progress")
                if (count < 0) {
                    if (expected.size != 0L) {
                        // Only a matching, complete DEFLATE stream missing part of its eight-byte gzip trailer
                        // is a cleanup candidate. A common header, an empty file or a failed read proves nothing.
                        if (expected.size in 1L..8L && compressed.size - expected.size >= 64L) {
                            missingTrailerBytes = expected.size
                        }
                        throw IOException("Incomplete backup readback")
                    }
                } else if (count > expected.size || !sink.rangeEquals(offset, expected.readByteString(count))) {
                    throw IOException("Backup readback mismatch")
                }
                return count
            }
        }
        verifying.gzip().buffer().use { input ->
            for (size in fragmentSizes) {
                checkCancelled()
                val bytes = ByteArray(size)
                var offset = 0
                while (offset < size) {
                    checkCancelled()
                    val count = input.read(bytes, offset, minOf(8192, size - offset))
                    if (count <= 0) throw IOException("Incomplete backup payload")
                    offset += count
                }
                checkCancelled()
                inspect(bytes)
            }
            if (!input.exhausted() || expected.size != 0L) throw IOException("Unexpected backup trailing data")
            checkCancelled()
        }
    }

    /** Reopen only after a clean, short EOF. A replacement or a changed length cancels removal. */
    fun confirmedShortWrite(open: () -> Source, checkCancelled: () -> Unit): Boolean {
        val missing = missingTrailerBytes
        if (missing == 0L) return false
        checkCancelled()
        val expected = compressed.clone()
        return open().use { source ->
            val buffer = Buffer()
            while (expected.size > missing) {
                checkCancelled()
                val count = source.read(buffer, minOf(8192L, expected.size - missing))
                if (count <= 0L || !buffer.rangeEquals(0, expected.readByteString(count))) return false
                buffer.skip(count)
            }
            checkCancelled()
            source.read(buffer, 1L) == -1L
        }
    }
}
// KMK <--
