package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.pager.L2RPagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerPageHolder
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonAdapter
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream

// KMK -->
/** A slow extension completes an old image after the user has moved beyond the adjacent chapter. */
internal class DelayedReaderNavigation {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = Injekt.get<ReaderPreferences>()
    private val undo = mutableListOf<() -> Unit>()

    private fun <T> set(pref: Preference<T>, value: T) {
        val present = pref.isSet()
        val saved = pref.get()
        undo += { if (present) pref.set(saved) else pref.delete() }
        pref.set(value)
    }

    suspend fun exercise() {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val manager = Injekt.get<SourceManager>()
        withTimeout(20_000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val previous = registry.value
        try {
            set(prefs.useAutoWebtoon(), false)
            set(prefs.defaultOrientationType(), ReaderOrientation.FREE.flagValue)
            set(prefs.pageLayout(), PagerConfig.PageLayout.SINGLE_PAGE)
            set(prefs.showNavigationOverlayNewUser(), false)
            set(prefs.showReadingMode(), false)
            set(prefs.fullscreen(), false)
            set(prefs.landscapeZoom(), false)
            set(prefs.preloadSize(), 0)
            set(prefs.aggressivePageLoading(), false)
            set(Injekt.get<PreferenceStore>().getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true), false)
            for (threads in listOf(1, 2)) {
                set(prefs.readerThreads(), threads)
                for (mode in listOf(ReadingMode.LEFT_TO_RIGHT, ReadingMode.WEBTOON)) {
                    set(prefs.defaultReadingMode(), mode.flagValue)
                    val source = DelayedSource(mode, if (threads == 1) 3 else 7)
                    registry.value = previous + (source.id to source)
                    withTimeout(55_000) { navigate(mode, source) }
                }
            }
        } finally {
            registry.value = previous
            undo.asReversed().forEach { it() }
        }
    }

    private class DelayedSource(mode: ReadingMode, val blockedIndex: Int) : HttpSource() {
        val started = CompletableDeferred<Job>()
        val release = CompletableDeferred<Unit>()
        override val name = "Delayed reader ${mode.name} $blockedIndex"
        override val lang = "en"
        override val supportsLatest = false
        override val baseUrl = "https://fixture.invalid/${System.nanoTime()}"
        val blockedUrl = "$baseUrl/1/$blockedIndex"
        private val image = ByteArrayOutputStream().use { bytes ->
            val bitmap = Bitmap.createBitmap(192, 640, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.DKGRAY)
                val canvas = Canvas(bitmap)
                val brush = Paint().apply { color = Color.WHITE }
                for (y in 10..620 step 17) {
                    canvas.drawRect(10f, y.toFloat(), 160f, y + 6f, brush)
                }
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, bytes))
                bytes.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

        override suspend fun getPageList(chapter: SChapter) = List(8) { i ->
            val url = "$baseUrl${chapter.url}/$i"
            Page(i, url, url)
        }

        override suspend fun getImage(page: Page): Response {
            val url = checkNotNull(page.imageUrl)
            if (url == blockedUrl) {
                started.complete(currentCoroutineContext().job)
                // Model an extension that returns even after cancellation. The test releases it in finally.
                withContext(NonCancellable) { release.await() }
            }
            return Response.Builder().request(Request.Builder().url(url).build())
                .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(image.toResponseBody()).build()
        }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    }

    private var observed = ""
    private var trace = NavigationTrace()

    /** Keep focus edges even when the system changes input windows between UI polls. */
    private class NavigationTrace {
        private val started = SystemClock.uptimeMillis()
        private val events = ArrayDeque<String>()
        private var lastState = ""
        private val requestField = runCatching {
            ReaderViewModel::class.java.getDeclaredField("chapterRequest").apply { isAccessible = true }
        }.getOrNull()

        // Polls and focus callbacks run on Main. Key injection runs on the instrumentation thread.
        fun observe(activity: ReaderActivity, event: String? = null) {
            val model = activity.viewModel
            val state = model.state.value
            val chapters = state.viewerChapters
            val prev = chapters?.prevChapter
            val sequence = runCatching { requestField?.getLong(model) }.getOrNull()
            val snapshot = "req=${sequence ?: "?"} curr=${chapters?.currChapter?.chapter?.id} " +
                "prev=${prev?.chapter?.id}:${prev?.state?.javaClass?.simpleName} " +
                "focus=${activity.hasWindowFocus()} loading=${state.isLoadingAdjacentChapter} dialog=${state.dialog?.javaClass?.simpleName}"
            if (event == null && lastState == snapshot) return
            lastState = snapshot
            record(if (event == null) snapshot else "$event $snapshot")
        }

        @Synchronized
        fun record(message: String) {
            if (events.size == 18) events.removeFirst()
            events.addLast("+${SystemClock.uptimeMillis() - started}ms $message")
        }

        @Synchronized
        override fun toString() = events.joinToString(" | ")
    }

    private suspend fun awaitUi(label: String, condition: () -> Boolean) {
        val ready = withTimeoutOrNull(12_000) {
            var done = false
            while (!done) {
                instrumentation.runOnMainSync { done = condition() }
                if (!done) delay(40)
            }
            true
        }
        check(ready == true) { "Reader did not reach $label ($observed) history=[$trace]" }
    }

    private fun visibleImage(view: View): Boolean = when (view) {
        is ReaderPageImageView -> view.diagnosticImageReady && view.getGlobalVisibleRect(Rect())
        is ViewGroup -> (0 until view.childCount).any { visibleImage(view.getChildAt(it)) }
        else -> false
    }

    private fun showing(activity: ReaderActivity, mode: ReadingMode, id: Long): Boolean {
        trace.observe(activity)
        val state = activity.viewModel.state.value
        val chapter = state.viewerChapters?.currChapter
        val pager = state.viewer as? L2RPagerViewer
        val attached = pager?.let {
            (0 until it.pager.childCount).mapNotNull { index ->
                val holder = it.pager.getChildAt(index) as? PagerPageHolder ?: return@mapNotNull null
                "${holder.page.index}:${holder.diagnosticImageReady}:${holder.getGlobalVisibleRect(Rect())}"
            }
        }
        val webtoon = state.viewer as? WebtoonViewer
        val page = webtoon?.currentPage as? ReaderPage
        val adapter = webtoon?.recycler?.adapter as? WebtoonAdapter
        val position = if (page != null) adapter?.items?.indexOf(page) ?: -1 else -1
        observed = "focus=${activity.hasWindowFocus()} mode=${state.viewer?.javaClass?.simpleName} " +
            "chapter=${chapter?.chapter?.id}/$id loading=${state.isLoadingAdjacentChapter} dialog=${state.dialog?.javaClass?.simpleName} " +
            "pages=${chapter?.pages?.map { it.status.javaClass.simpleName }} holders=$attached " +
            "webtoon=${adapter?.currentChapter?.chapter?.id}/${page?.chapter?.chapter?.id}:${page?.index} at $position"
        if (!activity.hasWindowFocus()) return false
        val current = chapter ?: return false
        if (current.chapter.id != id || state.isLoadingAdjacentChapter) return false
        return when (val viewer = state.viewer) {
            is L2RPagerViewer -> mode == ReadingMode.LEFT_TO_RIGHT && (0 until viewer.pager.childCount).any {
                val holder = viewer.pager.getChildAt(it) as? PagerPageHolder
                holder != null && holder.page.chapter === current && visibleImage(holder)
            }
            is WebtoonViewer ->
                mode == ReadingMode.WEBTOON && page?.chapter === current && adapter?.currentChapter === current &&
                    position >= 0 && !viewer.recycler.hasPendingAdapterUpdates() &&
                    viewer.recycler.findViewHolderForAdapterPosition(position)?.itemView?.let(::visibleImage) == true
            else -> false
        }
    }

    private suspend fun navigate(mode: ReadingMode, source: DelayedSource) {
        val row = BackupManga(
            source.id,
            source.baseUrl,
            source.name,
            viewer_flags = mode.flagValue,
            chapters = (1..3).map { n ->
                BackupChapter("/$n", "Chapter $n", chapterNumber = n.toFloat(), sourceOrder = 3L - n)
            },
        )
        MangaRestorer().restore(row, emptyList())
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(row.url, source.id))
        val chapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).sortedBy { it.chapterNumber }
        check(chapters.size == 3)
        val intent = ReaderActivity.newIntent(context, manga.id, chapters.first().id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val reader = instrumentation.startActivitySync(intent) as ReaderActivity
        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        observed = "$mode blocked page index ${source.blockedIndex}"
        trace = NavigationTrace()
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            trace.observe(reader, if (focused) "focus+" else "focus-")
        }
        try {
            instrumentation.runOnMainSync {
                reader.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
                trace.observe(reader, observed)
            }
            // For one worker, page four must already be blocked when the first visible frame is checked.
            val startup = source.blockedIndex == 3
            if (startup) {
                checkNotNull(withTimeoutOrNull(15_000) { source.started.await() }) { "$mode did not preload page four" }
            }
            awaitUi("$mode initial image (blocked page index ${source.blockedIndex})") { showing(reader, mode, chapters.first().id) }
            val original = checkNotNull(reader.viewModel.state.value.viewerChapters).currChapter
            val oldLoader = original.pageLoader as HttpPageLoader
            val held = checkNotNull(original.pages)[source.blockedIndex]
            // With two workers, request a page outside the initial preload after the first visible frame.
            if (!startup) check(held.status == Page.State.Queue && oldLoader.tryRetryPage(held))
            val transfer = checkNotNull(withTimeoutOrNull(12_000) { source.started.await() }) { "$mode did not request the delayed page" }
            check(held.status == Page.State.DownloadImage && !transfer.isCompleted)
            shell("am start -W -a android.settings.SETTINGS")
            awaitUi("$mode stopped") { reader in lifecycle.getActivitiesInStage(Stage.STOPPED) }
            shell("input keyevent KEYCODE_BACK")
            awaitUi("$mode resumed") {
                reader in lifecycle.getActivitiesInStage(Stage.RESUMED) && showing(reader, mode, chapters.first().id)
            }
            check(original.pageLoader === oldLoader && !oldLoader.isRecycled)
            suspend fun travel(forward: Boolean) {
                val route = if (forward) chapters.drop(1) else chapters.dropLast(1).asReversed()
                val key = if (forward) KeyEvent.KEYCODE_N else KeyEvent.KEYCODE_P
                val direction = if (forward) "chapter" else "return to"
                for (chapter in route) {
                    trace.record("send ${KeyEvent.keyCodeToString(key)} -> ${chapter.id}")
                    instrumentation.sendKeyDownUpSync(key)
                    awaitUi("$mode $direction ${chapter.chapterNumber}") { showing(reader, mode, chapter.id) }
                }
            }
            travel(forward = true)
            awaitUi("$mode old loader retired") { oldLoader.isRecycled && original.pageLoader == null }
            source.release.complete(Unit)
            transfer.join()
            awaitUi("$mode interrupted page reset") { held.status == Page.State.Queue }
            check(transfer.isCancelled && original.state == ReaderChapter.State.Wait && held.stream == null)
            check(!Injekt.get<ChapterCache>().isImageInCache(source.blockedUrl))
            awaitUi("$mode after late return") { showing(reader, mode, chapters.last().id) }
            travel(forward = false)
            val reopened = checkNotNull(reader.viewModel.state.value.viewerChapters).currChapter
            val fresh = checkNotNull(reopened.pages)[source.blockedIndex]
            val freshLoader = reopened.pageLoader as HttpPageLoader
            check(fresh !== held && freshLoader !== oldLoader)
            if (!startup && fresh.status == Page.State.Queue) freshLoader.tryRetryPage(fresh)
            awaitUi("$mode new loader completed") { fresh.status == Page.State.Ready }
            check(fresh.stream != null && held.stream == null && oldLoader.isRecycled)
            // Each command must deliver a visible frame. Also cover warm transitions with no artificial delay.
            if (mode == ReadingMode.WEBTOON) {
                repeat(2) {
                    travel(forward = true)
                    travel(forward = false)
                }
            }
        } finally {
            source.release.complete(Unit)
            instrumentation.runOnMainSync {
                val observer = reader.window.decorView.viewTreeObserver
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(focus)
                reader.finish()
            }
            withContext(NonCancellable) {
                awaitUi("$mode finished") { reader.isDestroyed }
            }
        }
    }
}
// KMK <--
