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

    @Test
    fun `readback verifies exact multi-chunk payload`() {
        val expected = ByteArray(20000) { it.toByte() }
        BoundedBackupPayload.verifyWritten(Buffer().write(expected), expected)
    }

    @Test
    fun `readback rejects truncation corruption and trailing bytes`() {
        val expected = byteArrayOf(1, 2, 3)
        for (actual in listOf(byteArrayOf(1, 2), byteArrayOf(1, 9, 3), byteArrayOf(1, 2, 3, 4))) {
            assertThrows(IOException::class.java) {
                BoundedBackupPayload.verifyWritten(Buffer().write(actual), expected)
            }
        }
    }

    @Test
    fun `readback propagates cancellation`() {
        var checks = 0
        val expected = ByteArray(20000)
        assertThrows(CancellationException::class.java) {
            BoundedBackupPayload.verifyWritten(Buffer().write(expected), expected) {
                if (++checks > 1) throw CancellationException("fixture")
            }
        }
    }

    @Test
    fun `bounded write preserves bytes and checks cancellation between chunks`() {
        val bytes = ByteArray(20000) { it.toByte() }
        val output = Buffer()
        BoundedBackupPayload.write(output, bytes)
        assertArrayEquals(bytes, output.readByteArray())

        var checks = 0
        assertThrows(CancellationException::class.java) {
            BoundedBackupPayload.write(Buffer(), bytes) {
                if (++checks > 1) throw CancellationException("fixture")
            }
        }
    }

    @Test
    fun `streamed gzip readback detects damaged trailer and trailing bytes`() {
        val bytes = ByteArray(20000) { it.toByte() }
        val encoded = ByteArrayOutputStream().also { output ->
            GZIPOutputStream(output).use { it.write(bytes) }
        }.toByteArray()
        val encodedSource: Source = Buffer().write(encoded)
        encodedSource.gzip().buffer().use {
            BoundedBackupPayload.verifyWritten(it, bytes)
        }
        for (damaged in listOf(
            encoded.copyOf(encoded.size - 2),
            encoded.copyOf().also { it[it.lastIndex - 4] = (it[it.lastIndex - 4].toInt() xor 1).toByte() },
            encoded + byteArrayOf(1),
        )) {
            assertThrows(IOException::class.java) {
                val damagedSource: Source = Buffer().write(damaged)
                damagedSource.gzip().buffer().use {
                    BoundedBackupPayload.verifyWritten(it, bytes)
                }
            }
        }
    }

    @Test
    fun `decoded native readback must equal prepared bytes`() {
        val expected = byteArrayOf(8, 1, 16, 2)
        BoundedBackupPayload.requireExactDecodedPayload(expected.copyOf(), expected)
        assertThrows(IOException::class.java) {
            BoundedBackupPayload.requireExactDecodedPayload(byteArrayOf(8, 1, 16, 3), expected)
        }
    }
}
