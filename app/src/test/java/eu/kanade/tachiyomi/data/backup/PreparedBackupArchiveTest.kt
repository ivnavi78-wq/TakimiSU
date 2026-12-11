package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Random
import java.util.concurrent.CancellationException

// KMK -->
class PreparedBackupArchiveTest {
    private val payload = ByteArray(100_000).also { Random(13).nextBytes(it) }

    private fun prepare(): Pair<PreparedBackupArchive, ByteArray> = runBlocking {
        val archive = PreparedBackupArchive()
        archive.encode({}) { emit ->
            emit(payload.copyOfRange(0, 12345))
            emit(payload.copyOfRange(12345, payload.size))
        }
        val written = Buffer()
        archive.writeTo(written) {}
        archive to written.readByteArray()
    }

    @Test
    fun `verify closed gzip and recover original fragments exactly`() {
        val (archive, data) = prepare()
        assertArrayEquals(payload, archive.readVerified(Buffer().write(data)) {})
    }

    @Test
    fun `reject truncated extended and modified provider output`() {
        for (change in listOf<(ByteArray) -> ByteArray>(
            { it.copyOf(it.size - 1) },
            { it + 1.toByte() },
            { it.apply { this[4] = (this[4] + 1).toByte() } },
        )) {
            val (archive, data) = prepare()
            assertThrows(IOException::class.java) { archive.readVerified(Buffer().write(change(data))) {} }
        }
    }

    @Test
    fun `cancellation interrupts readback and write between chunks`() {
        val (archive, data) = prepare()
        var calls = 0
        assertThrows(CancellationException::class.java) {
            archive.writeTo(Buffer()) { if (++calls == 3) throw CancellationException() }
        }
        calls = 0
        assertThrows(CancellationException::class.java) {
            archive.readVerified(Buffer().write(data)) { if (++calls == 3) throw CancellationException() }
        }
    }
}
// KMK <--
