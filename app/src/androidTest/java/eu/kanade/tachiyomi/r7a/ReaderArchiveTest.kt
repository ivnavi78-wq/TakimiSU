package eu.kanade.tachiyomi.r7a

import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.ArchivePageLoader
import eu.kanade.tachiyomi.ui.reader.loader.EpubPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.core.archive.ArchiveReader
import mihon.core.archive.EpubReader
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// KMK -->
class ReaderArchiveTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val assets = instrumentation.context.assets

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun open(file: File): ArchiveReader =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { ArchiveReader(it) }

    @Test
    fun archiveModesAndEpub() = runBlocking {
        val file = File.createTempFile("reader-contract", ".zip", context.cacheDir)
        val mode = Injekt.get<ReaderPreferences>().archiveReaderMode()
        val original = if (mode.isSet()) mode.get() else null
        try {
            val first = assets.open("r7a/page.jpg").use { it.readBytes() }
            val second = assets.open("r7a/page.webp").use { it.readBytes() }
            val third = assets.open("r7a/page.avif").use { it.readBytes() }
            val zip = archive("10.avif" to third, "2.jpg" to first, "X.jpg" to second)
            // ZipOutputStream refuses duplicate paths. Rename the equal-length local and central names.
            val marker = "X.jpg".encodeToByteArray()
            var replaced = 0
            for (i in 0..zip.size - marker.size) {
                if (marker.indices.all { zip[i + it] == marker[it] }) {
                    zip[i] = '2'.code.toByte()
                    replaced++
                }
            }
            assertEquals(2, replaced)
            file.writeBytes(zip)
            for (setting in listOf(
                ReaderPreferences.ArchiveReaderMode.LOAD_FROM_FILE,
                ReaderPreferences.ArchiveReaderMode.LOAD_INTO_MEMORY,
                ReaderPreferences.ArchiveReaderMode.CACHE_TO_DISK,
            )) {
                mode.set(setting)
                val loader = ArchivePageLoader(open(file))
                try {
                    val pages = loader.getPages()
                    assertEquals(3, pages.size)
                    for (index in listOf(1, 0, 2, 1)) {
                        val actual = checkNotNull(pages[index].stream).invoke().use { it.readBytes() }
                        assertArrayEquals("mode $setting page $index", listOf(first, second, third)[index], actual)
                    }
                } finally {
                    loader.recycle()
                }
            }
            open(file).use { reader ->
                val selected = reader.useEntries { it.last() }
                checkNotNull(reader.getInputStream(selected)).use { stream ->
                    reader.close()
                    assertArrayEquals(second, stream.readBytes())
                    assertTrue(runCatching { reader.getInputStream(selected) }.exceptionOrNull() is IllegalStateException)
                }
            }

            val root = """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>"""
            val book = """
                <package>
                <manifest>
                  <item id="end" href="end.webp" media-type="image/webp"/>
                  <item id="page" href="text/page.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine><itemref idref="page"/><itemref idref="end"/></spine>
                </package>
            """.trimIndent()
            val html = """<html><body><img src="../a%20b.jpg#part"/><img src="../../../outside"/></body></html>"""
            file.writeBytes(
                archive(
                    "META-INF/container.xml" to root.encodeToByteArray(),
                    "OPS/book.opf" to book.encodeToByteArray(),
                    "OPS/text/page.xhtml" to html.encodeToByteArray(),
                    "OPS/end.webp" to second,
                    "OPS/a b.jpg" to first,
                ),
            )
            val epub = EpubReader(open(file))
            val loader = EpubPageLoader(epub)
            try {
                val cancelled = runCatching { epub.getImagesFromPages { throw CancellationException("stop") } }
                assertTrue(cancelled.exceptionOrNull() is CancellationException)
                assertEquals("OPS/a b.jpg", epub.getFirstImageFromPages())
                val pages = loader.getPages()
                assertEquals(2, pages.size)
                assertArrayEquals(first, checkNotNull(pages[0].stream).invoke().use { it.readBytes() })
                assertArrayEquals(second, checkNotNull(pages[1].stream).invoke().use { it.readBytes() })
            } finally {
                loader.recycle()
            }
        } finally {
            if (original == null) mode.delete() else mode.set(original)
            file.delete()
        }
        Unit
    }

    @Test
    fun readerDiskCache() = runBlocking {
        val cache = Injekt.get<ChapterCache>()
        val first = Chapter.create().copy(mangaId = 1L, url = "23")
        val second = Chapter.create().copy(mangaId = 12L, url = "3")
        val stale = cache.beginPageListSession(first)
        val current = cache.beginPageListSession(first)
        val other = cache.beginPageListSession(second)
        cache.finishPageListSession(current, first, listOf(Page(0, "first")))
        cache.finishPageListSession(other, second, listOf(Page(0, "second")))
        cache.finishPageListSession(stale, first, listOf(Page(0, "stale")))
        withTimeout(10_000) {
            while (true) {
                val a = runCatching { cache.getPageListFromCache(first).single().url }.getOrNull()
                val b = runCatching { cache.getPageListFromCache(second).single().url }.getOrNull()
                if (a == "first" && b == "second") break
                delay(50)
            }
        }

        val url = "https://fixture.invalid/reader-cache.png"
        fun response(data: ByteArray) = Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(data.toResponseBody())
            .build()
        val original = assets.open("r7a/page.jpg").use { it.readBytes() }
        assertTrue(cache.putImageToCache(url, response(original)))
        val failure = runCatching { cache.putImageToCache(url, response(byteArrayOf())) }
        assertTrue(failure.exceptionOrNull() is java.io.IOException)
        assertArrayEquals(original, cache.getImageFile(url).readBytes())
        var checks = 0
        val interrupted = runCatching {
            cache.putImageToCache(url, response(ByteArray(64 * 1024))) {
                if (++checks > 2) throw CancellationException("detached")
            }
        }
        assertTrue(interrupted.exceptionOrNull() is CancellationException)
        assertArrayEquals(original, cache.getImageFile(url).readBytes())
        val replacement = assets.open("r7a/page.webp").use { it.readBytes() }
        assertTrue(cache.putImageToCache(url, response(replacement)))
        assertArrayEquals(replacement, cache.getImageFile(url).readBytes())

        // Clear while a replacement has a dirty file and an earlier successful entry.
        checks = 0
        val writing = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        val obsolete = async(Dispatchers.IO) {
            cache.putImageToCache(url, response(ByteArray(64 * 1024))) {
                if (++checks == 3) {
                    writing.countDown()
                    check(cleared.await(10, TimeUnit.SECONDS))
                }
            }
        }
        try {
            check(writing.await(10, TimeUnit.SECONDS))
            cache.clear()
        } finally {
            cleared.countDown()
        }
        check(!obsolete.await() && !cache.isImageInCache(url) && !cache.getImageFile(url).exists())

        // A response arriving after clear must not replace a newer editor's completed file.
        val beforeNetwork = cache.beginImageRequest()
        cache.clear()
        check(cache.putImageToCache(url, response(replacement)))
        check(!cache.putImageToCache(url, response(original), beforeNetwork))
        assertArrayEquals(replacement, cache.getImageFile(url).readBytes())
        check(cache.clear() >= 1)

        // Short write without a stream exception, after the last byte but before editor.commit().
        val dirty = File(cache.getImageFile(url).path + ".tmp")
        var truncated = false
        val short = runCatching {
            cache.putImageToCache(url, response(original)) {
                if (dirty.length() == original.size.toLong()) {
                    java.io.RandomAccessFile(dirty, "rw").use { it.setLength(1L) }
                    truncated = true
                }
            }
        }
        check(truncated && short.exceptionOrNull() is java.io.IOException)
        check(!dirty.exists() && !cache.isImageInCache(url) && !cache.getImageFile(url).exists())
        assertTrue(cache.putImageToCache(url, response(original)))
        assertArrayEquals(original, cache.getImageFile(url).readBytes())
        checkNotNull(BitmapFactory.decodeFile(cache.getImageFile(url).path)).recycle()
    }

    @Test
    fun readerChapterOwnership() = runBlocking {
        val file = File.createTempFile("reader-owner", ".cbz", context.cacheDir)
        val chapters = (1L..5L).map { ReaderChapter(Chapter.create().copy(id = it, url = "chapter-$it")) }
        val loaders = mutableListOf<ArchivePageLoader>()
        var viewer: ViewerChapters? = null

        suspend fun load(chapter: ReaderChapter) {
            val attempt = chapter.beginLoad() ?: return
            val loader = ArchivePageLoader(open(file))
            loaders.add(loader)
            check(chapter.attachLoader(attempt, loader))
            val pages = loader.getPages().onEach { it.chapter = chapter }
            check(chapter.finishLoad(attempt, loader, pages, null))
        }

        try {
            val original = assets.open("r7a/page.jpg").use { it.readBytes() }
            file.writeBytes(archive("1.jpg" to original))
            val abandoned = chapters.last()
            val cancelled = runCatching {
                abandoned.withLoadReference {
                    load(abandoned)
                    throw CancellationException("viewer closed before publication")
                }
            }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
            assertTrue(loaders.single().isRecycled)
            assertTrue(abandoned.beginLoad() == null)

            for (index in listOf(0, 1, 2, 1, 2, 3, 4, 0, 4, 3, 2, 1, 0)) {
                val chapter = chapters[index]
                chapter.withLoadReference {
                    load(chapter)
                    val next = ViewerChapters(chapter, chapters.getOrNull(index - 1), chapters.getOrNull(index + 1))
                    next.ref()
                    viewer?.unref()
                    viewer = next
                }
                for ((i, candidate) in chapters.withIndex()) {
                    if (i in (index - 1)..(index + 1)) {
                        load(candidate)
                        val page = checkNotNull(candidate.pages).single()
                        assertArrayEquals(original, checkNotNull(page.stream).invoke().use { it.readBytes() })
                    } else {
                        assertEquals(ReaderChapter.State.Wait, candidate.state)
                        assertTrue(candidate.beginLoad() == null)
                    }
                }
                assertEquals(if (index == 0 || index == 4) 2 else 3, loaders.count { !it.isRecycled })
            }
        } finally {
            viewer?.unref()
            file.delete()
        }
        assertTrue(loaders.all { it.isRecycled })
    }

    @Test
    fun nativeSpread() {
        val left = checkNotNull(ImageUtil.decodeSpreadPage { assets.open("r7a/page.jpg") })
        try {
            val right = checkNotNull(ImageUtil.decodeSpreadPage { assets.open("r7a/page.webp") })
            try {
                val merged = ImageUtil.mergeBitmaps(left, right, true, 4)
                val image = merged.inputStream().use { checkNotNull(BitmapFactory.decodeStream(it)) }
                try {
                    assertEquals(132, image.width)
                    assertEquals(48, image.height)
                } finally {
                    image.recycle()
                }
                val bytes = Buffer().write(assets.open("r7a/page.jpg").use { it.readBytes() })
                val size = bytes.size
                ImageUtil.chooseBackground(context, bytes.peek())
                assertEquals(size, bytes.size)
                assertFalse(left.isRecycled || right.isRecycled)
            } finally {
                right.recycle()
            }
        } finally {
            left.recycle()
        }
    }
}
// KMK <--
