package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.download.DownloadStore
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.decoder.ImageDecoder
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.GZIPOutputStream

// KMK -->
class PlatformContractsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val assets = instrumentation.context.assets

    private val fixtureSource = object : HttpSource() {
        override val name = "R7A device fixture"
        override val lang = "en"
        override val supportsLatest = false
        override val baseUrl = "https://fixture.invalid"
    }

    private fun store(): DownloadStore {
        val installed = Injekt.get<SourceManager>()
        val sources = object : SourceManager by installed {
            override fun get(sourceKey: Long) = if (sourceKey == fixtureSource.id) fixtureSource else installed.get(sourceKey)
        }
        return DownloadStore(context, sourceManager = sources)
    }

    @Test
    fun decodeReaderFormats() {
        for (extension in listOf("jpg", "webp", "avif", "jxl", "heic")) {
            val decoder = assets.open("r7a/page.$extension").use { checkNotNull(ImageDecoder.newInstance(it)) { extension } }
            try {
                val bitmap = checkNotNull(decoder.decode()) { extension }
                try {
                    assertEquals(extension, 64, bitmap.width)
                    assertEquals(extension, 48, bitmap.height)
                    val pixel = bitmap.getPixel(32, 24)
                    assertTrue(extension, Color.red(pixel) > 190 && Color.green(pixel) < 55 && Color.blue(pixel) < 55)
                } finally {
                    bitmap.recycle()
                }
            } finally {
                decoder.recycle()
            }
        }
    }

    @Test
    fun galleryReplacementSurvivesSourceFailure() {
        val saver = ImageSaver(context)
        val name = UUID.randomUUID().toString()
        val location = Location.Pictures.create("R7A-fixture")
        val page = assets.open("r7a/page.jpg").use { it.readBytes() }
        val uri = saver.save(Image.Page({ page.inputStream() }, name, location))
        try {
            val cover = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            try {
                cover.eraseColor(Color.BLUE)
                assertEquals(uri, saver.save(Image.Cover(cover, name, location)))
            } finally {
                cover.recycle()
            }
            fun read() = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val before = read()
            assertFalse(before.contentEquals(page))
            val broken = object : java.io.InputStream() {
                var position = 0
                override fun read(): Int {
                    if (position == 12000) throw IOException("fixture read interrupted")
                    val next = page[position % page.size].toInt() and 255
                    position++
                    return next
                }
            }
            val failure = runCatching { saver.save(Image.Page({ broken }, name, location)) }.exceptionOrNull()
            assertTrue("expected the interrupted input to fail", failure is IOException)
            assertArrayEquals(before, read())
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private suspend fun restore(source: Long, title: String) {
        val chapter = BackupChapter("$title/Chapter", "Chapter", read = true, bookmark = true, chapterNumber = 1F)
        val backup = Backup(listOf(BackupManga(source, title, title, chapters = listOf(chapter))))
        val document = File.createTempFile("r7a.many.dots.in.this.fixture.document.", ".tachibk", context.cacheDir)
        try {
            GZIPOutputStream(document.outputStream()).use { it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), backup)) }
            val uri = document.getUriCompat(context)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream").setPackage(context.packageName)
            assertTrue("file manager can resolve the backup", context.packageManager.queryIntentActivities(view, 0).isNotEmpty())
            val options = RestoreOptions(true, false, false, false, false, false)
            assertTrue(BackupRestoreJob.start(context, uri, options))
            assertTrue(document.delete())
            withTimeout(90_000) {
                while (context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().any { !it.state.isFinished }) delay(100)
            }
            assertEquals(WorkInfo.State.SUCCEEDED, context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().first().state)
            val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(title, source))
            val restored = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
            assertTrue(restored.bookmark && restored.read)
        } finally {
            document.delete()
        }
    }

    @Test
    fun seedQueue() = runBlocking {
        restore(fixtureSource.id, "R7A queue")
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R7A queue", fixtureSource.id))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val queue = store()
        queue.addAll(listOf(Download(fixtureSource, manga, chapter)))
        assertEquals(listOf(chapter.id), queue.restore().map { it.download.chapter.id })
        // Persist outstanding SharedPreferences.apply writes before the host terminates this process.
        assertTrue(context.getSharedPreferences("active_downloads", 0).edit().putBoolean("fixture_flush", true).commit())
    }

    @Test
    fun verifyQueueInNewProcess() = runBlocking {
        val queue = store()
        val recovered = queue.restore().single().download
        assertEquals("R7A queue", recovered.manga.title)
        assertEquals("Chapter", recovered.chapter.name)
        assertTrue(recovered.chapter.bookmark && recovered.chapter.read)
        queue.remove(recovered)
        assertTrue(queue.restore().isEmpty())
    }

    @Test
    fun rotateLocalReader() = runBlocking {
        val root = File(context.filesDir, "r7a-library").apply { mkdirs() }
        Injekt.get<StoragePreferences>().baseStorageDirectory().set(Uri.fromFile(root).toString())
        val local = withTimeout(10_000) {
            val manager = Injekt.get<StorageManager>()
            while (manager.getLocalSourceDirectory()?.uri?.path?.startsWith(root.path + "/") != true) delay(100)
            checkNotNull(manager.getLocalSourceDirectory())
        }
        val pages = checkNotNull(checkNotNull(local.createDirectory("R7A reader")).createDirectory("Chapter"))
        assets.open("r7a/page.jpg").use { src -> checkNotNull(pages.createFile("001.jpg")).openOutputStream().use { src.copyTo(it) } }
        restore(0L, "R7A reader")
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R7A reader", 0L))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val intent = ReaderActivity.newIntent(context, manga.id, chapter.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)) {
                instrumentation.runOnMainSync { activity.requestedOrientation = orientation }
                withTimeout(12_000) {
                    while (true) {
                        var ready = false
                        instrumentation.runOnMainSync {
                            val view = activity.window.decorView
                            ready = view.width > 0 && view.height > 0 && view.rootWindowInsets != null &&
                                (view.width > view.height) == (orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) &&
                                !activity.isFinishing && activity.hasWindowFocus()
                        }
                        if (ready) break
                        delay(100)
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findWebView(view.getChildAt(index))?.let { return it }
        return null
    }

    @Test
    fun webViewRecoversAfterRendererExit() {
        repeat(2) { attempt ->
            val page = "data:text/html,<title>R7A</title><p>device fixture</p>"
            val intent = WebViewActivity.newIntent(context, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = instrumentation.startActivitySync(intent)
            try {
                var ready = false
                val deadline = SystemClock.elapsedRealtime() + 20_000
                while (!ready && SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.runOnMainSync {
                        val web = findWebView(activity.window.decorView)
                        if (web?.title == "R7A") ready = attempt == 1 || web.webViewRenderProcess?.terminate() == true
                    }
                    if (!ready) SystemClock.sleep(100)
                }
                assertTrue("WebView rendered the local fixture", ready)
                if (attempt == 0) {
                    val end = SystemClock.elapsedRealtime() + 8_000
                    while (!activity.isFinishing && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
                    assertTrue("renderer exit closed its activity", activity.isFinishing)
                }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }
}
// KMK <--
