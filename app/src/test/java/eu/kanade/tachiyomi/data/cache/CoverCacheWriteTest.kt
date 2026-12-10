package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.io.InputStream

// KMK -->
class CoverCacheWriteTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `complete cover replaces the previous image and removes temporary data`() {
        val cover = File(directory, "custom-cover").apply { writeText("previous") }
        val replacement = ByteArray(24_000) { (it % 251).toByte() }

        replacement.inputStream().use { writeCoverFile(it, cover) }

        assertArrayEquals(replacement, cover.readBytes())
        assertEquals(listOf(cover.name), directory.list()?.toList())
    }

    @Test
    fun `failed source retains previous cover and does not leave a partial new cover`() {
        val previous = File(directory, "previous-cover").apply { writeText("previous") }
        val absent = File(directory, "new-cover")

        for (cover in listOf(previous, absent)) {
            val input = object : InputStream() {
                private var firstRead = true

                override fun read(): Int = throw IOException("Fixture interrupted cover")

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (!firstRead) throw IOException("Fixture interrupted cover")
                    firstRead = false
                    bytes[offset] = 1
                    return 1
                }
            }
            input.use {
                assertThrows(IOException::class.java) { writeCoverFile(it, cover) }
            }
        }

        assertEquals("previous", previous.readText())
        assertFalse(absent.exists())
        assertEquals(listOf(previous.name), directory.list()?.toList())
    }

    @Test
    fun `empty replacement preserves the previous cover`() {
        val cover = File(directory, "custom-cover").apply { writeText("previous") }

        byteArrayOf().inputStream().use {
            assertThrows(IOException::class.java) { writeCoverFile(it, cover) }
        }

        assertEquals("previous", cover.readText())
        assertEquals(listOf(cover.name), directory.list()?.toList())
    }
}
// KMK <--
