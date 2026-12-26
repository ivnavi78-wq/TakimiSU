package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.ChapterRequestPolicy
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.network.serializedMangaUpdate
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.min

/**
 * Loader used to load chapters from an online source.
 */
internal class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    // KMK -->
    private val recoveryManga: Manga? = null,
    // KMK <--
    private val chapterCache: ChapterCache = Injekt.get(),
    // SY -->
    private val readerPreferences: ReaderPreferences = Injekt.get(),
    sourcePreferences: SourcePreferences = Injekt.get(),
    // SY <--
) : PageLoader() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * A queue used to manage requests one by one while allowing priorities.
     */
    // KMK -->
    private val workers = readerPreferences.readerThreads().get().coerceAtLeast(1)
    private val queue = PageRequestQueue<Int, ReaderPage>(workers) { it.index }
    // KMK <--
    private val ownershipLock = Any()
    private val cacheChapter = chapter.chapter.toDomainChapter()
    private val cacheSession = cacheChapter?.let(chapterCache::beginPageListSession)
    private var ownedPages: List<ReaderPage>? = null

    private val preloadSize = /* SY --> */ readerPreferences.preloadSize().get() // SY <--

    // SY -->
    private val dataSaver = DataSaver(source, sourcePreferences)
    // SY <--

    init {
        // EXH -->
        // KMK -->
        repeat(workers) {
            // KMK <--
            // EXH <--
            scope.launchIO {
                while (true) {
                    val work = queue.take() ?: break
                    // KMK --> Cancel only the current transfer, never the worker that serves the queue.
                    var result: Page.State = Page.State.Queue
                    try {
                        val priority = if (work.priority > 0) SourceRequestPriority.READER else SourceRequestPriority.USER_ACTION
                        result = coroutineScope {
                            queue.bind(work.key, currentCoroutineContext().job)
                            currentCoroutineContext().ensureActive()
                            LibraryCallCancellation.duringFetch {
                                internalLoadPage(work.value, priority, work.forceRefresh)
                            }
                        }
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (e: Exception) {
                        result = Page.State.Error(e)
                    } finally {
                        queue.finish(work.key, interrupted = result == Page.State.Queue) {
                            work.value.status = result
                        }
                    }
                    // KMK <--
                }
            }
            // EXH -->
        }
        // EXH <--
    }

    override var isLocal: Boolean = false

    internal var diagnosticPageListPath: String? = null
        private set

    // KMK -->
    private suspend fun <T> readerRequest(useLimiter: Boolean, request: suspend () -> T): T {
        if (!useLimiter) return LibraryCallCancellation.duringFetch(block = request)
        return SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.READER) {
            try {
                LibraryCallCancellation.duringFetch(block = request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                SourceRateLimiter.onRequestFailure(source.id, SourceFailureSignal.from(e), SourceRequestPriority.READER)
                throw e
            }
        }
    }

    private suspend fun loadRemotePages(useLimiter: Boolean): List<Page> {
        val original = chapter.chapter
        val failure = try {
            return readerRequest(useLimiter) { source.getPageList(original) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val reason = PageListRecovery.failure(e) ?: throw e
            if (SourceFailureSignal.from(e).stopImmediateRetry) throw e
            PageListFailure(reason, e)
        }
        val manga = recoveryManga ?: throw failure
        if (manga.id != original.manga_id || manga.source != source.id || original.url.isBlank()) throw failure
        fun row(entry: SChapter) = PageListRecovery.Row(entry.url, entry.name, entry.chapter_number.toDouble(), entry.scanlator, entry.memo)
        return try {
            withTimeoutOrNull(8_000L) {
                val refresh = readerRequest(useLimiter) {
                    source.serializedMangaUpdate(manga.toSManga(), emptyList(), fetchDetails = false, fetchChapters = true)
                }
                if (refresh.manga.url != manga.url) return@withTimeoutOrNull null
                val index = PageListRecovery.replacement(
                    row(original),
                    refresh.chapters.map(::row),
                    original.last_page_read > 0 || chapter.requestedPage > 0,
                ) ?: return@withTimeoutOrNull null
                val updated = refresh.chapters[index]
                currentCoroutineContext().ensureActive()
                val recovered = readerRequest(useLimiter) { source.getPageList(updated) }
                if (recovered.isEmpty()) return@withTimeoutOrNull null
                diagnosticPageListPath = "refreshed_page_list"
                recovered
            } ?: throw failure
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (SourceFailureSignal.from(e).stopImmediateRetry) throw e
            throw failure
        }
    }
    // KMK <--

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = try {
            chapterCache.getPageListFromCache(checkNotNull(cacheChapter)).also {
                diagnosticPageListPath = "page_list_cache"
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            currentCoroutineContext().ensureActive()
            diagnosticPageListPath = "source_fetch"
            val useLimiter = Injekt.get<PreferenceStore>()
                .getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true).get()
            // KMK -->
            loadRemotePages(useLimiter)
            // KMK <--
        }
        // SY -->
        val rp = pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl)
        }
        currentCoroutineContext().ensureActive()
        synchronized(ownershipLock) {
            if (isRecycled || !scope.isActive) throw CancellationException("Page loader recycled")
            ownedPages = rp
        }
        if (readerPreferences.aggressivePageLoading().get()) {
            rp.forEach {
                if (it.status == Page.State.Queue) {
                    queue.offer(it, 0)
                }
            }
        } else if (rp.isNotEmpty()) {
            // TakimiSU v2.4.2: сразу запускаем закачку первых 4 страниц с приоритетом 0 (не мешает прыжку по закладке)
            val startIdx = if (!chapter.chapter.read || readerPreferences.preserveReadingPosition().get()) {
                chapter.chapter.last_page_read
            } else {
                0
            }.coerceIn(0, rp.lastIndex)
            val endIdx = min(startIdx + 4, rp.size)
            for (i in startIdx until endIdx) {
                val p = rp[i]
                if (p.status == Page.State.Queue) {
                    queue.offer(p, if (i == startIdx) 1 else 0)
                }
            }
        }
        return rp
        // SY <--
    }

    /**
     * Loads a page through the queue. Handles re-enqueueing pages if they were evicted from the cache.
     */
    override suspend fun loadPage(page: ReaderPage): Unit = withIOContext {
        if (!scope.isActive) return@withIOContext
        // KMK --> Register visible demand even if a speculative transfer already started.
        val observed = page.status
        val imageUrl = page.imageUrl
        val evicted = observed == Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)
        val queuedPages = mutableListOf<PageRequestQueue.Ticket<Int>>()
        if (observed != Page.State.Ready || evicted) {
            queue.offer(page, 1, joinActive = true) {
                when {
                    page.status == Page.State.Queue -> true
                    page.status !== observed || page.imageUrl != imageUrl -> false
                    observed !is Page.State.Error && !evicted -> false
                    else -> {
                        page.status = Page.State.Queue
                        true
                    }
                }
            }?.let { queuedPages.add(it) }
        }
        // KMK <--
        queuedPages += preloadNextPages(page, preloadSize)

        suspendCancellableCoroutine<Nothing> { continuation ->
            continuation.invokeOnCancellation {
                queuedPages.forEach(queue::cancel)
            }
        }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        tryRetryPage(page)
    }

    internal fun tryRetryPage(page: ReaderPage): Boolean {
        if (!scope.isActive) return false
        // Mutate the page only if no worker owns it. Ready pages can have a decode
        // error in the viewer even though the network loader reported success.
        return queue.offer(page, 2, forceRefresh = true) {
            if (page.status != Page.State.Queue && page.status != Page.State.Ready && page.status !is Page.State.Error) {
                false
            } else {
                // EXH: resolve the image URL again on an explicit retry.
                if (source.isEhBasedSource()) page.imageUrl = null
                page.status = Page.State.Queue
                true
            }
        } != null
    }

    override fun recycle() {
        val pagesToSave = synchronized(ownershipLock) {
            if (isRecycled) return
            super.recycle()
            ownedPages?.map { Page(it.index, it.url, it.imageUrl) }.also { ownedPages = null }
        }
        queue.close()
        scope.cancel()

        // A newer loader may already own this chapter by the time the IO job runs.
        // Always retire the cache session, even if the load produced no pages.
        val session = cacheSession
        val chapterToCache = cacheChapter
        if (session != null && chapterToCache != null) {
            // KMK --> Never publish a recovered list under the stale chapter key.
            chapterCache.finishPageListSession(session, chapterToCache, pagesToSave.takeUnless { diagnosticPageListPath == "refreshed_page_list" })
            // KMK <--
        }
    }

    /**
     * Preloads the given [amount] of pages after the [currentPage] with a lower priority.
     *
     * @return a list of demand tickets added to the queue
     */
    private fun preloadNextPages(currentPage: ReaderPage, amount: Int): List<PageRequestQueue.Ticket<Int>> {
        val pageIndex = currentPage.index
        val pages = currentPage.chapter.pages ?: return emptyList()
        if (pageIndex !in pages.indices || pageIndex == pages.lastIndex || amount <= 0) return emptyList()

        return pages
            .subList(pageIndex + 1, (pageIndex + 1) + min(amount, pages.size - pageIndex - 1))
            .mapNotNull {
                if (it.status == Page.State.Queue) {
                    queue.offer(it, 0)
                } else {
                    null
                }
            }
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    // KMK -->
    private suspend fun internalLoadPage(page: ReaderPage, priority: SourceRequestPriority, forceRefresh: Boolean): Page.State {
        val prefStore = Injekt.get<PreferenceStore>()
        val maxRetries = prefStore.getInt(TakimiReaderSession.AUTO_RETRY_COUNT_PREF_KEY, 2).get().coerceIn(0, 3)
        val useLimiter = prefStore.getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true).get()

        val started = android.os.SystemClock.elapsedRealtime()
        val timing = TakimiTimings.begin(TakimiTimings.Metric.READER_IMAGE_CACHE, started)
        var requestedSource = false
        var completed = false
        var outcome = "unfinished"
        var refreshedImageUrl = false
        var failure: Exception? = null
        try {
            for (attempt in 0..maxRetries) {
                currentCoroutineContext().ensureActive()
                try {
                    if (page.imageUrl.isNullOrEmpty()) {
                        page.status = Page.State.LoadPage
                        page.imageUrl = if (useLimiter) {
                            SourceRateLimiter.withPermitOrDefer(source.id, priority) {
                                requestedSource = true
                                source.getImageUrl(page)
                            }
                        } else {
                            requestedSource = true
                            source.getImageUrl(page)
                        }
                    }
                    val imageUrl = page.imageUrl!!

                    var fetchedImage = false
                    val cachedFile = chapterCache.getImageFile(imageUrl)
                    if (forceRefresh || !chapterCache.isImageInCache(imageUrl) || !cachedFile.exists() || cachedFile.length() == 0L) {
                        page.status = Page.State.DownloadImage
                        val loadContext = currentCoroutineContext()
                        // KMK -->
                        suspend fun download(): Boolean {
                            requestedSource = true
                            val generation = chapterCache.beginImageRequest()
                            val response = source.getImage(page, dataSaver)
                            return chapterCache.putImageToCache(imageUrl, response, generation) { loadContext.ensureActive() }
                        }
                        fetchedImage = if (useLimiter) {
                            SourceRateLimiter.withPermitOrDefer(source.id, priority) { download() }
                        } else {
                            download()
                        }
                        // KMK <--
                        if (forceRefresh && !fetchedImage) {
                            throw java.io.IOException("Image cache entry is busy")
                        }
                    }

                    if (!cachedFile.exists() || cachedFile.length() == 0L) {
                        throw java.io.IOException("Cache file missing after write")
                    }

                    if (useLimiter && fetchedImage) {
                        SourceRateLimiter.onResponseCode(source.id, 200)
                    }
                    currentCoroutineContext().ensureActive()
                    page.stream = { cachedFile.inputStream() }
                    completed = true
                    outcome = "returned"
                    return Page.State.Ready
                } catch (e: CancellationException) {
                    // A source can abandon its own nested operation while this page still has a live holder.
                    currentCoroutineContext().ensureActive()
                    outcome = "failed"
                    failure = e
                    return Page.State.Error(e)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    // KMK -->
                    val signal = SourceFailureSignal.from(e)
                    if (useLimiter && !signal.deferred) {
                        SourceRateLimiter.onRequestFailure(source.id, signal, priority)
                    }
                    val retry = ChapterRequestPolicy.imageRetry(
                        signal,
                        android.os.SystemClock.elapsedRealtime() - started,
                        canRefreshUrl = !refreshedImageUrl && page.url.isNotBlank() && !page.imageUrl.isNullOrEmpty() && page.url != page.imageUrl,
                    )
                    if (retry == ChapterRequestPolicy.Retry.STOP || attempt >= maxRetries) {
                        outcome = if (signal.deferred) "deferred" else "failed"
                        failure = e
                        return Page.State.Error(e)
                    }
                    if (retry == ChapterRequestPolicy.Retry.REFRESH_URL) {
                        refreshedImageUrl = true
                        page.imageUrl = null
                        delay(400L)
                        continue
                    }
                    // KMK <--
                    delay(600L * (1L shl attempt))
                }
            }
            error("Page request exhausted without a result")
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Throwable) {
            outcome = "threw"
            throw e
        } finally {
            val metric = when {
                !completed -> TakimiTimings.Metric.READER_IMAGE_FAILURE
                requestedSource -> TakimiTimings.Metric.READER_IMAGE_SOURCE
                else -> TakimiTimings.Metric.READER_IMAGE_CACHE
            }
            TakimiTimings.finish(
                timing,
                outcome,
                dataPath = when {
                    requestedSource -> "source_fetch"
                    completed -> "image_cache"
                    else -> null
                },
                metric = metric,
                // KMK -->
                reasonCounts = if (timing != null && !completed && outcome != "cancelled") {
                    failure?.let { mapOf(ChapterRequestPolicy.reason(it) to 1) }
                } else {
                    null
                },
                // KMK <--
            )
        }
    }

    // KMK <--

    // EXH -->
    fun boostPage(page: ReaderPage) {
        if (scope.isActive && page.status == Page.State.Queue) {
            queue.offer(page, 2)
        }
    }
    // EXH <--
}
