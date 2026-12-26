package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
        val fragments = mutableListOf<ByteArray>()
        archive.verifyFragments(Buffer().write(data), {}) { fragments.add(it) }
        assertEquals(listOf(12345, payload.size - 12345), fragments.map { it.size })
        assertArrayEquals(payload, fragments[0] + fragments[1])
    }

    @Test
    fun `reject truncated extended and modified provider output`() {
        for (change in listOf<(ByteArray) -> ByteArray>(
            { it.copyOf(it.size - 1) },
            { it + 1.toByte() },
            { it.apply { this[4] = (this[4] + 1).toByte() } },
        )) {
            val (archive, data) = prepare()
            assertThrows(IOException::class.java) { archive.verifyFragments(Buffer().write(change(data)), {}) {} }
        }
    }

    @Test
    fun `only a repeated exact match through the last compressed byte permits cleanup`() {
        val (archive, data) = prepare()
        for (missing in 1..8) {
            val short = data.copyOf(data.size - missing)
            assertThrows(IOException::class.java) { archive.verifyFragments(Buffer().write(short), {}) {} }
            assertTrue(archive.confirmedShortWrite({ Buffer().write(short) }) {})
            assertFalse(archive.confirmedShortWrite({ Buffer().write(short.copyOf(short.size - 1)) }) {})
            assertFalse(archive.confirmedShortWrite({ Buffer().write(short).writeByte(7) }) {})
            assertFalse(archive.confirmedShortWrite({ Buffer().write(short.clone().apply { this[lastIndex]++ }) }) {})
            assertThrows(IOException::class.java) { archive.confirmedShortWrite({ throw IOException("revoked") }) {} }
            assertThrows(CancellationException::class.java) {
                archive.confirmedShortWrite({ Buffer().write(short) }) { throw CancellationException() }
            }
        }
        archive.verifyFragments(Buffer().write(data), {}) {}
        assertFalse(archive.confirmedShortWrite({ error("already valid") }) {})
    }

    @Test
    fun `no cleanup after empty header only failed read or replaced destination`() {
        val (archive, data) = prepare()
        for (bytes in listOf(ByteArray(0), data.copyOf(10), data.copyOf(data.size - 9), data + 3.toByte(), byteArrayOf(77))) {
            assertThrows(IOException::class.java) { archive.verifyFragments(Buffer().write(bytes), {}) {} }
            assertFalse(archive.confirmedShortWrite({ error("unrelated destination") }) {})
        }
        val dropped = object : okio.ForwardingSource(Buffer().write(data, 0, data.size - 1)) {
            override fun read(sink: Buffer, byteCount: Long): Long =
                super.read(sink, byteCount).also { if (it < 0) throw IOException("close failed") }
        }
        assertThrows(IOException::class.java) { archive.verifyFragments(dropped, {}) {} }
        assertFalse(archive.confirmedShortWrite({ error("failed read") }) {})
    }

    @Test
    fun `provider error on close cancels deletion even after an apparently clean short EOF`() {
        val (archive, data) = prepare()
        val failed = object : okio.ForwardingSource(Buffer().write(data, 0, data.size - 1)) {
            override fun close() {
                super.close()
                throw IOException("provider failed on close")
            }
        }
        val failure = assertThrows(IOException::class.java) { archive.verifyFragments(failed, {}) {} }
        assertTrue(failure.suppressed.any { it.message == "provider failed on close" })
        assertFalse(archive.confirmedShortWrite({ error("must not reopen an uncertain file") }) {})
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
            archive.verifyFragments(Buffer().write(data), { if (++calls == 3) throw CancellationException() }) {}
        }
    }
}
// KMK <--
