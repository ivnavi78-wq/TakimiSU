package eu.kanade.tachiyomi.data.export

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import java.io.ByteArrayOutputStream
import java.io.IOException

// KMK -->
class LibraryExporterTest {

    private val uri = mockk<Uri>()
    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context> {
        every { contentResolver } returns resolver
    }
    private val options = LibraryExporter.ExportOptions(
        includeTitle = false,
        includeAuthor = true,
        includeArtist = true,
    )
    private val favorites = listOf(Manga.create().copy(ogAuthor = "Last, First", ogArtist = "Painter \"A\""))

    @Test
    fun `provider without an output stream does not report successful export`() = runTest {
        every { resolver.openOutputStream(uri) } returns null
        var completed = false

        val failure = runCatching {
            LibraryExporter.exportToCsv(context, uri, favorites, options) { completed = true }
        }.exceptionOrNull()

        assertInstanceOf(IOException::class.java, failure)
        assertFalse(completed)
    }

    @Test
    fun `completion follows successful write and close with independent columns`() = runTest {
        var closed = false
        var completed = false
        val output = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                closed = true
            }
        }
        every { resolver.openOutputStream(uri) } returns output

        LibraryExporter.exportToCsv(context, uri, favorites, options) {
            assertTrue(closed)
            completed = true
        }

        assertTrue(completed)
        assertEquals("\"Last, First\",\"Painter \"\"A\"\"\"", output.toString(Charsets.UTF_8.name()))
    }

    @Test
    fun `provider failure while closing does not report successful export`() = runTest {
        val output = object : ByteArrayOutputStream() {
            override fun close() {
                throw IOException("Fixture provider close failure")
            }
        }
        every { resolver.openOutputStream(uri) } returns output
        var completed = false

        val failure = runCatching {
            LibraryExporter.exportToCsv(context, uri, favorites, options) { completed = true }
        }.exceptionOrNull()

        assertInstanceOf(IOException::class.java, failure)
        assertFalse(completed)
    }
}
// KMK <--
