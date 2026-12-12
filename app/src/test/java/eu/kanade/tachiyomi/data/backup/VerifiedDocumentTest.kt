package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

// KMK -->
class VerifiedDocumentTest {
    private val payload = ByteArray(32017) { (it % 233).toByte() }

    @Test
    fun neverReplaceExistingOrOpenAnEmptyPayload() {
        for (bytes in listOf(payload, ByteArray(0))) {
            assertThrows(IOException::class.java) {
                writeVerifiedDocument(bytes, { payload.inputStream() }, { error("opened output") }) {}
            }
        }
    }

    @Test
    fun providerFaultsAreReportedBeforeSuccessAndFreshRetryWorks() {
        for (fault in listOf("short", "corrupt", "extra", "close", "unavailable", "none")) {
            var reads = 0
            var closed = false
            val output = object : ByteArrayOutputStream() {
                override fun close() {
                    closed = true
                    if (fault == "close") throw IOException("close failure")
                }
            }
            fun export() = writeVerifiedDocument(
                payload,
                read = {
                    if (++reads == 1) {
                        ByteArray(0).inputStream()
                    } else {
                        check(closed)
                        val written = output.toByteArray()
                        when (fault) {
                            "short" -> written.copyOf(written.size - 1)
                            "corrupt" -> written.apply { this[8193] = 0 }
                            "extra" -> written + 0.toByte()
                            "unavailable" -> throw IOException("grant revoked")
                            else -> written
                        }.inputStream()
                    }
                },
                write = { output },
            ) {}
            if (fault == "none") {
                export()
                assertArrayEquals(payload, output.toByteArray())
            } else {
                assertThrows(IOException::class.java) { export() }
            }
            assertEquals(if (fault == "close") 1 else 2, reads)
        }
    }

    @Test
    fun cancellationAfterFirstChunkDoesNotWriteTheRestOrReportSuccess() {
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            writeVerifiedDocument(payload, { ByteArray(0).inputStream() }, { output }) {
                if (output.size() != 0) throw CancellationException()
            }
        }
        assertEquals(8192, output.size())
    }
}
// KMK <--
