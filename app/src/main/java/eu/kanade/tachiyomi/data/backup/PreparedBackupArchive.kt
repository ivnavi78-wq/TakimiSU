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
    private var decodedSize = 0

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

    /** Consume the prepared segments while inflating the exact bytes returned by the provider. */
    fun readVerified(source: Source, checkCancelled: () -> Unit): ByteArray {
        val verifying = object : ForwardingSource(source) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                checkCancelled()
                val offset = sink.size
                val count = super.read(sink, byteCount)
                if (count == 0L && byteCount > 0L) throw IOException("Backup readback made no progress")
                if (count < 0) {
                    if (compressed.size != 0L) throw IOException("Incomplete backup readback")
                } else if (count > compressed.size || !sink.rangeEquals(offset, compressed.readByteString(count))) {
                    throw IOException("Backup readback mismatch")
                }
                return count
            }
        }
        return verifying.gzip().buffer().use { input ->
            checkCancelled()
            val bytes = ByteArray(decodedSize)
            var offset = 0
            while (offset < bytes.size) {
                checkCancelled()
                val count = input.read(bytes, offset, minOf(8192, bytes.size - offset))
                if (count <= 0) throw IOException("Incomplete backup payload")
                offset += count
            }
            if (!input.exhausted() || compressed.size != 0L) throw IOException("Unexpected backup trailing data")
            checkCancelled()
            bytes
        }
    }
}
// KMK <--
