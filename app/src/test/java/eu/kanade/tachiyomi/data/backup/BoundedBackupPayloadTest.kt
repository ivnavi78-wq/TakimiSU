package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.CancellationException
import okio.Buffer
import okio.Source
import okio.buffer
import okio.gzip
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

class BoundedBackupPayloadTest {
    @Test
    fun `exact boundary is accepted`() {
        val bytes = ByteArray(32) { it.toByte() }
        assertArrayEquals(bytes, BoundedBackupPayload.read(Buffer().write(bytes), 32))
    }

    @Test
    fun `oversized and empty payloads are rejected`() {
        assertThrows(IOException::class.java) {
            BoundedBackupPayload.read(Buffer().write(ByteArray(33)), 32)
        }
        assertThrows(IOException::class.java) {
            BoundedBackupPayload.read(Buffer(), 32)
        }
    }

    @Test
    fun `limit applies after gzip expansion`() {
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(ByteArray(4096)) }
        val compressedSource: Source = Buffer().write(compressed.toByteArray())
        compressedSource.gzip().buffer().use { source ->
            assertThrows(IOException::class.java) {
                BoundedBackupPayload.read(source, 1024)
            }
        }
    }

    @Test
    fun `cancellation is not converted into invalid backup error`() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            BoundedBackupPayload.read(Buffer().write(ByteArray(16384)), 16384) {
                if (++checks > 1) throw CancellationException("fixture")
            }
        }
    }

    @Test
    fun `empty encoded backup cannot be written`() {
        assertThrows(IOException::class.java) {
            BoundedBackupPayload.checkEncodedSize(ByteArray(0))
        }
    }
}
