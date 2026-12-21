package eu.kanade.tachiyomi.r7a

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.BannerEdit
import eu.kanade.tachiyomi.ui.reader.BannerHashEntry
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.loader.ArchivePageLoader
import eu.kanade.tachiyomi.ui.reader.loader.EpubPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.core.archive.ArchiveReader
import mihon.core.archive.CbzCrypto
import mihon.core.archive.EpubReader
import mihon.core.archive.ZipWriter
import okhttp3.OkHttpClient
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
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicIntegerArray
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
            verifyArchiveFailures(file, first)
            verifyProviderArchives()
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

    private fun verifyArchiveFailures(file: File, image: ByteArray) {
        val target = checkNotNull(UniFile.fromFile(file))
        val interrupted = object : InputStream() {
            var left = 9_000
            override fun read(): Int {
                if (--left < 0) throw IOException("interrupted fixture")
                return 1
            }
        }
        val partial = runCatching {
            ZipWriter(context, target).use { it.write(interrupted, "page.jpg") }
        }.exceptionOrNull()
        check(partial is IOException && interrupted.left < 0)
        val password = Injekt.get<SecurityPreferences>().cbzPassword()
        val old = if (password.isSet()) password.get() else null
        try {
            val correct = CbzCrypto.encryptCbz("reader-fixture")
            password.set(correct)
            ZipWriter(context, target, true).use { it.write(image.inputStream(), "page.jpg") }
            val saved = file.readBytes()
            password.set(CbzCrypto.encryptCbz("other-fixture"))
            val rejection = runCatching {
                open(file).use { archive ->
                    check(archive.encrypted && archive.wrongPassword == true)
                    ArchivePageLoader(archive)
                }
            }.exceptionOrNull()
            check(rejection?.message == "Incorrect archive password") { "Expected password rejection, got ${rejection?.javaClass}" }
            password.set(correct)
            open(file).use { archive ->
                check(archive.encrypted && archive.wrongPassword == false)
                assertArrayEquals(image, checkNotNull(archive.getInputStream("page.jpg")).use { it.readBytes() })
            }
            assertArrayEquals(saved, file.readBytes())
        } finally {
            if (old == null) password.delete() else password.set(old)
        }
    }

    private suspend fun verifyProviderArchives() = coroutineScope {
        val provider = instrumentation.context.packageName
        val uri = DocumentsContract.buildDocumentUri("$provider.r7a.documents", "verified")
        fun grants(action: String) {
            val command = "am start -W -a $action -n $provider/dev.takimisu.fixture.DocumentGrant"
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
        val resolver = context.contentResolver
        fun mapped() = checkNotNull(resolver.openFileDescriptor(uri, "r")).use { ArchiveReader(it) }
        // Original 7z, stored RAR4 and TAR fixtures. Two 1x1 RGB PNGs, red 254 (10.png) and 3 (2.png).
        val fixtures = listOf(
            "N3q8ryccAAOoGZA5sQAAAAAAAAAgAAAAAAAAAGHgqdwARJQFxHon9vfuiY5QkIizqtVQIJYzd/L5Gy/Sixp8YD8/O5mGScNRcCZ7f6l8RdBs/GXrmd5gpR4l5OdZM6CJCFn6KlVNKUb3W43EluRxV6dtKbHe/n8HQAAAgTMHrg/TNZE9QMCQ00PE4fnoqvTOEO5T0ez5ieP1AHQYCzQWzaW8uXsGJtJXcEGVUcWILEqQSKmKRvDCTHMHNgkL+rqWv/3JVtzz7oNOIvP//6KbwAAXBlkBCVgABwsBAAEjAwEBBV0AAIAADFkKAdKGb6cAAA==",
            "UmFyIRoHAM+QcwAADQAAAAAAAAAuCnQAgCYARQAAAEUAAAADbFZQ/QAAIVQUMAYApIEAADEwLnBuZ4lQTkcNChoKAAAADUlIRFIAAAABAAAAAQgCAAAAkHdT3gAAAAxJREFUeJxj+MfAAAAC/gD/KCYEHgAAAABJRU5ErkJggoiTdACAJQBFAAAARQAAAANR7lg4AAAhVBQwBQCkgQAAMi5wbmeJUE5HDQoaCgAAAA1JSERSAAAAAQAAAAEIAgAAAJB3U94AAAAMSURBVHicY2BmYAAAAA0ABE/D/tIAAAAASUVORK5CYIIEsHsAAAcA",
        ).map { Base64.decode(it, Base64.DEFAULT) }
        // Compress only the embedded TAR padding. The provider receives the raw archive.
        val packed = Base64.decode(
            "H4sIAAAAAAACA+3TPQ4BQRjG8ZcoROwFFKISlczKWjVZYZslOMCKhE7ER6h1OgdwBmeQKPQO4ByqZZZEoZQQ4v9LZp43k5lM9ZgqPxoO5K2UZlvWLbXnVKYqPub7uW3bJcko+YDZZNod6y/lP62aXs1IpBJ6NNy609IZCVc8qvf1vH3SkXSdcmex6Z0PO5FoIJdcNpYOH7tVz9lW/KXgVxXeX/+X+m8q+v9t/ff7fnhNYo19cKT/AAAAAAAAAAAAAAAAX+EKwmOpJAAoAAA=",
            Base64.DEFAULT,
        )
        val tar = java.util.zip.GZIPInputStream(packed.inputStream()).use { it.readBytes() }
        grants("r7a.export")
        try {
            for (data in fixtures + listOf(tar)) {
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(data) }
                val loader = ArchivePageLoader(mapped())
                try {
                    val pages = loader.getPages()
                    check(pages.size == 2)
                    val pixels = pages.map { page ->
                        checkNotNull(page.stream).invoke().use {
                            val bitmap = checkNotNull(BitmapFactory.decodeStream(it))
                            try {
                                Color.red(bitmap.getPixel(0, 0))
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                    assertEquals(listOf(3, 254), pixels)
                } finally {
                    loader.recycle()
                }
                mapped().use { reader ->
                    val entry = reader.useEntries { it.first() }
                    checkNotNull(reader.getInputStream(entry)).use { stream ->
                        assertEquals(137, stream.read())
                        val closed = async(Dispatchers.IO) { reader.close() }
                        val tail = stream.readBytes()
                        closed.await()
                        assertEquals(68, tail.size)
                        check(runCatching { reader.getInputStream(entry) }.exceptionOrNull() is IllegalStateException)
                    }
                }
                assertArrayEquals(data, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        } finally {
            grants("r7a.end")
        }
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

        // Abort a truncated replacement before committing over a good entry.
        val incomplete = runCatching {
            cache.putImageToCache(url, response(replacement)) {
                if (dirty.length() == replacement.size.toLong()) {
                    java.io.RandomAccessFile(dirty, "rw").use { it.setLength(2L) }
                }
            }
        }
        check(incomplete.exceptionOrNull() is IOException)
        assertArrayEquals(original, cache.getImageFile(url).readBytes())

        // Inject ENOSPC after a dirty block, while a decoder owns the committed file and Clear advances the generation.
        val openDirty = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val failing = async(Dispatchers.IO) {
            runCatching {
                cache.putImageToCache(url, response(ByteArray(64 * 1024))) {
                    if (dirty.length() > 0) {
                        openDirty.complete(Unit)
                        check(resume.await(10, TimeUnit.SECONDS))
                        throw IOException(ErrnoException("write", OsConstants.ENOSPC))
                    }
                }
            }.exceptionOrNull()
        }
        try {
            withTimeout(10_000) { openDirty.await() }
            cache.getImageFile(url).inputStream().use { input ->
                cache.clear()
                resume.countDown()
                val failed = failing.await()
                assertEquals(OsConstants.ENOSPC, (failed?.cause as ErrnoException).errno)
                checkNotNull(BitmapFactory.decodeStream(input)).recycle()
            }
            check(!dirty.exists() && !cache.isImageInCache(url) && !cache.getImageFile(url).exists())
            check(cache.putImageToCache(url, response(replacement)))
            checkNotNull(BitmapFactory.decodeFile(cache.getImageFile(url).path)).recycle()
        } finally {
            resume.countDown()
        }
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
        visiblePageInterruptsPreload()
        DelayedReaderNavigation().exercise()
    }

    private suspend fun visiblePageInterruptsPreload() = withTimeout(30_000) {
        val prefs = Injekt.get<ReaderPreferences>()
        val threads = prefs.readerThreads()
        val preload = prefs.preloadSize()
        val aggressive = prefs.aggressivePageLoading()
        val oldThreads = if (threads.isSet()) threads.get() else null
        val oldPreload = if (preload.isSet()) preload.get() else null
        val oldAggressive = if (aggressive.isSet()) aggressive.get() else null
        val image = assets.open("r7a/page.jpg").use { it.readBytes() }
        val attempts = AtomicIntegerArray(9)
        val entered = List(9) { CompletableDeferred<Unit>() }
        val exited = List(9) { CompletableDeferred<Unit>() }
        val session = System.nanoTime()
        val fixture = OkHttpClient.Builder().eventListenerFactory(LibraryCallCancellation)
            .addInterceptor { chain ->
                val index = chain.request().url.pathSegments.last().toInt()
                val attempt = attempts.incrementAndGet(index)
                entered[index].complete(Unit)
                if (index in setOf(1, 5, 7) && attempt == 1) {
                    val end = SystemClock.elapsedRealtime() + 8_000L
                    while (!chain.call().isCanceled() && SystemClock.elapsedRealtime() < end) Thread.sleep(10)
                    if (chain.call().isCanceled()) exited[index].complete(Unit)
                    throw IOException("blocked fixture")
                }
                if (index == 4 && attempt == 1) throw IOException("HTTP 451")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(image.toResponseBody()).build()
            }.build()
        val source = object : HttpSource() {
            override val name = "Reader priority fixture"
            override val lang = "en"
            override val baseUrl = "https://fixture.invalid/$session"
            override val supportsLatest = false
            override suspend fun getPageList(chapter: SChapter) = List(9) { Page(it, "$baseUrl/$it", "$baseUrl/$it") }
            override suspend fun getImage(page: Page): Response {
                if (page.index == 8) throw CancellationException("source stopped its own child")
                return fixture.newCall(Request.Builder().url(checkNotNull(page.imageUrl)).build()).execute()
            }
        }
        val chapter = ReaderChapter(Chapter.create().copy(id = 9, mangaId = 8, url = "active-$session"))
        threads.set(1)
        preload.set(0)
        aggressive.set(false)
        val loader = HttpPageLoader(chapter, source)
        try {
            val pages = loader.getPages().onEach { it.chapter = chapter }
            chapter.state = ReaderChapter.State.Loaded(pages)
            entered[1].await()
            val visible = launch { loader.loadPage(pages[4]) }
            exited[1].await()
            pages[4].statusFlow.first { it is Page.State.Error }
            check(loader.tryRetryPage(pages[4]))
            pages[4].statusFlow.first { it == Page.State.Ready }
            visible.cancelAndJoin()
            pages[1].statusFlow.first { it == Page.State.Ready }
            check(attempts[1] == 2 && attempts[4] == 2)
            val detached = launch { loader.loadPage(pages[5]) }
            entered[5].await()
            detached.cancelAndJoin()
            exited[5].await()
            pages[5].statusFlow.first { it == Page.State.Queue }
            val sourceStopped = launch { loader.loadPage(pages[8]) }
            pages[8].statusFlow.first { it is Page.State.Error }
            sourceStopped.cancelAndJoin()
            val next = launch { loader.loadPage(pages[6]) }
            pages[6].statusFlow.first { it == Page.State.Ready }
            assertArrayEquals(image, checkNotNull(pages[6].stream).invoke().use { it.readBytes() })
            next.cancelAndJoin()
            val retired = launch { loader.loadPage(pages[7]) }
            entered[7].await()
            loader.recycle()
            exited[7].await()
            retired.cancelAndJoin()
            pages[7].statusFlow.first { it == Page.State.Queue }
            check(attempts[5] == 1 && attempts[6] == 1 && attempts[7] == 1)
        } finally {
            loader.recycle()
            if (oldThreads == null) threads.delete() else threads.set(oldThreads)
            if (oldPreload == null) preload.delete() else preload.set(oldPreload)
            if (oldAggressive == null) aggressive.delete() else aggressive.set(oldAggressive)
        }
        Unit
    }

    private fun transformedBanner() {
        val bmp = Bitmap.createBitmap(1153, 600, Bitmap.Config.ARGB_8888)
        val data = try {
            val canvas = android.graphics.Canvas(bmp)
            val ink = android.graphics.Paint()
            for (column in 0..18) {
                ink.color = if (column % 2 == 0) Color.DKGRAY else Color.LTGRAY
                canvas.drawRect(column * 64f, 0f, (column + 1) * 64f, 600f, ink)
            }
            val bytes = Buffer()
            check(bmp.compress(Bitmap.CompressFormat.PNG, 100, bytes.outputStream()))
            bytes.readByteArray()
        } finally {
            bmp.recycle()
        }
        val left = ImageUtil.splitInHalf(Buffer().write(data), ImageUtil.Side.LEFT, 0).use { it.readByteArray() }
        val right = ImageUtil.splitInHalf(Buffer().write(data), ImageUtil.Side.RIGHT, 0)
        val rotated = ImageUtil.rotateImage(right, 90f)
        checkNotNull(BitmapFactory.decodeStream(rotated.inputStream())).apply {
            check(width == 600 && height == 577)
            recycle()
        }
        rotated.close()
        val rules = TakimiBannerFilterStore
        rules.init(context)
        val stored = rules.exportEntriesStrict()
        val hash = checkNotNull(rules.pageHash { left.inputStream() })
        val group = "R6-fixture-transformed"
        val entry = BannerHashEntry(hash, scanlator = group, edgeOnly = true)
        try {
            check(rules.importEntriesChecked(listOf(entry, entry)))
            check(rules.exportEntriesStrict().count { it == entry } == 1)
            val page = Buffer().write(left)
            val filtered = (0 until 512).filter { rules.isBlocked(page, group, it, 512) }
            assertEquals(listOf(0, 1, 510, 511), filtered)
            check(!rules.isBlocked(page, "another group", 0, 512))
            assertArrayEquals(left, page.readByteArray())
        } finally {
            check(rules.removeRule(entry) == BannerEdit.SAVED)
        }
        assertEquals(stored, rules.exportEntriesStrict())
        val gif = Base64.decode(
            "R0lGODlhAQABAIAAAAAAAP///yH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAQABAAACAkQBACH5BAAKAAAALAAAAAABAAEAAAICTAEAOw==",
            Base64.DEFAULT,
        )
        val source = Buffer().write(gif)
        check(ImageUtil.rotateImage(source, 90f) === source)
        check(ImageUtil.splitInHalf(source, ImageUtil.Side.RIGHT, 0) === source)
        check(rules.pageHash { gif.inputStream() } == null)
        assertArrayEquals(gif, source.readByteArray())
    }

    @Test
    fun nativeSpread() {
        transformedBanner()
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
