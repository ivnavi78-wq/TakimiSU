package eu.kanade.tachiyomi.ui.reader

import eu.kanade.tachiyomi.ui.reader.viewer.readPageBuffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException

// KMK -->
class PageBufferTest {
    private val bytes = ByteArray(500_003) { it.toByte() }

    private class TestPage(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closes = 0
        override fun close() {
            closes++
        }
    }

    @Test
    fun `a short last read preserves every byte and closes once`() {
        val page = TestPage(bytes)
        assertArrayEquals(bytes, page.readPageBuffer {}.readByteArray())
        assertEquals(1, page.closes)
    }

    @Test
    fun `a detached holder stops draining the stream`() {
        val page = TestPage(bytes)
        assertThrows(CancellationException::class.java) {
            page.readPageBuffer { if (page.available() < bytes.size) throw CancellationException() }
        }
        assertTrue(page.available() in 1 until bytes.size)
        assertEquals(1, page.closes)
    }

    @Test
    fun `a stalled stream cannot spin in the reader`() {
        val stalled = object : ByteArrayInputStream(bytes) {
            var attempts = 0
            override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                check(++attempts == 1)
                return 0
            }
        }
        assertThrows(IOException::class.java) { stalled.readPageBuffer {} }
    }

    @Test
    fun `read failure is not returned as an image`() {
        val broken = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, off: Int, len: Int): Int = throw IOException()
        }
        assertThrows(IOException::class.java) { broken.readPageBuffer {} }
    }
}
// KMK <--
