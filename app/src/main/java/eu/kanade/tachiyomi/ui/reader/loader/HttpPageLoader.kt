package eu.kanade.tachiyomi.ui.reader.loader

import java.util.concurrent.ConcurrentHashMap
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.preference.PreferenceStore
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.PriorityBlockingQueue
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.math.min

/**
 * Loader used to load chapters from an online source.
 */
@OptIn(DelicateCoroutinesApi::class)
internal class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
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
    private val queue = PriorityBlockingQueue<PriorityPage>()

    // TakimiSU v2.4.2 --> Atomic per-page lock prevents duplicate concurrent downloads
    private val inFlightPages = ConcurrentHashMap<Int, Boolean>()
    // TakimiSU v2.4.2 <--

    private val preloadSize = /* SY --> */ readerPreferences.preloadSize().get() // SY <--

    // SY -->
    private val dataSaver = DataSaver(source, sourcePreferences)
    // SY <--

    init {
        // EXH -->
        repeat(readerPreferences.readerThreads().get()) {
            // EXH <--
            scope.launchIO {
                flow {
                    while (true) {
                        emit(runInterruptible { queue.take() }.page)
                    }
                }
                    .filter { it.status == Page.State.Queue }
                    .collect { page ->
                        if (inFlightPages.putIfAbsent(page.index, true) != null) return@collect
                        try {
                            if (page.status == Page.State.Queue) {
                                internalLoadPage(page)
                            }
                        } finally {
                            inFlightPages.remove(page.index)
                        }
                    }
            }
            // EXH -->
        }
        // EXH <--
    }

    override var isLocal: Boolean = false

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = try {
            chapterCache.getPageListFromCache(chapter.chapter.toDomainChapter()!!)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            currentCoroutineContext().ensureActive()
            val useLimiter = Injekt.get<PreferenceStore>()
                .getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true).get()
            if (useLimiter) {
                SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.READER) {
                    source.getPageList(chapter.chapter)
                }
            } else {
                source.getPageList(chapter.chapter)
            }
        }
        // SY -->
        val rp = pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl)
        }
        if (readerPreferences.aggressivePageLoading().get()) {
            rp.forEach {
                if (it.status == Page.State.Queue) {
                    queue.offer(PriorityPage(it, 0))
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
                    queue.offer(PriorityPage(p, 0))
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
        val imageUrl = page.imageUrl

        // Check if the image has been deleted
        if (page.status == Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
            page.status = Page.State.Queue
        }

        // Automatically retry failed pages when subscribed to this page
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }

        val queuedPages = mutableListOf<PriorityPage>()
        if (page.status == Page.State.Queue) {
            queuedPages += PriorityPage(page, 1).also { queue.offer(it) }
        }
        queuedPages += preloadNextPages(page, preloadSize)

        suspendCancellableCoroutine<Nothing> { continuation ->
            continuation.invokeOnCancellation {
                queuedPages.forEach {
                    if (it.page.status == Page.State.Queue) {
                        queue.remove(it)
                    }
                }
            }
        }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (!scope.isActive || inFlightPages.containsKey(page.index)) return
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }
        // EXH -->
        // Grab a new image URL on EXH sources
        if (source.isEhBasedSource()) {
            page.imageUrl = null
        }

        if (readerPreferences.readerInstantRetry().get()) {
            boostPage(page)
        } else {
            // EXH <--
            queue.offer(PriorityPage(page, 2))
        }
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        scope.cancel()
        queue.clear()

        // Cache current page list progress for online chapters to allow a faster reopen
        chapter.pages?.let { pages ->
            launchIO {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl) }
                    chapterCache.putPageListToCache(chapter.chapter.toDomainChapter()!!, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Preloads the given [amount] of pages after the [currentPage] with a lower priority.
     *
     * @return a list of [PriorityPage] that were added to the [queue]
     */
    private fun preloadNextPages(currentPage: ReaderPage, amount: Int): List<PriorityPage> {
        val pageIndex = currentPage.index
        val pages = currentPage.chapter.pages ?: return emptyList()
        if (pageIndex !in pages.indices || pageIndex == pages.lastIndex || amount <= 0) return emptyList()

        return pages
            .subList(pageIndex + 1, (pageIndex + 1) + min(amount, pages.size - pageIndex - 1))
            .mapNotNull {
                if (it.status == Page.State.Queue) {
                    PriorityPage(it, 0).apply { queue.offer(this) }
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
    private suspend fun internalLoadPage(page: ReaderPage) {
        val prefStore = Injekt.get<PreferenceStore>()
        val maxRetries = prefStore.getInt(TakimiReaderSession.AUTO_RETRY_COUNT_PREF_KEY, 2).get().coerceIn(0, 3)
        val useLimiter = prefStore.getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true).get()

        var refreshedImageUrl = false
        for (attempt in 0..maxRetries) {
            currentCoroutineContext().ensureActive()
            try {
                if (page.imageUrl.isNullOrEmpty()) {
                    page.status = Page.State.LoadPage
                    page.imageUrl = if (useLimiter) {
                        SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.READER) {
                            source.getImageUrl(page)
                        }
                    } else {
                        source.getImageUrl(page)
                    }
                }
                val imageUrl = page.imageUrl!!

                var fetchedImage = false
                val cachedFile = chapterCache.getImageFile(imageUrl)
                if (!chapterCache.isImageInCache(imageUrl) || !cachedFile.exists() || cachedFile.length() == 0L) {
                    page.status = Page.State.DownloadImage
                    val imageResponse = if (useLimiter) {
                        SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.READER) {
                            source.getImage(page, dataSaver)
                        }
                    } else {
                        source.getImage(page, dataSaver)
                    }
                    chapterCache.putImageToCache(imageUrl, imageResponse)
                    fetchedImage = true
                }

                val verifiedFile = chapterCache.getImageFile(imageUrl)
                if (!verifiedFile.exists() || verifiedFile.length() == 0L) {
                    throw java.io.IOException("Cache file missing after write")
                }

                if (useLimiter && fetchedImage) {
                    SourceRateLimiter.onResponseCode(source.id, 200)
                }
                currentCoroutineContext().ensureActive()
                page.stream = { chapterCache.getImageFile(imageUrl).inputStream() }
                page.status = Page.State.Ready
                return
            } catch (e: CancellationException) {
                page.status = Page.State.Queue
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val cooldown = generateSequence<Throwable>(e) { cause ->
                    cause.cause?.takeUnless { it === cause }
                }.take(8).any {
                    it is SourceRateLimiter.SourceCooldownException || it is HostCooldownException
                }
                if (cooldown) {
                    page.status = Page.State.Error(e)
                    return
                }
                val msg = e.message.orEmpty()
                val lowMsg = msg.lowercase()
                val detectedCode = Regex("""\b(?:429|503|502|504|403|401|404|410)\b""")
                    .find(lowMsg)?.value?.toIntOrNull()
                    ?: if ("cloudflare" in lowMsg) 403 else null
                if (useLimiter && detectedCode != null) {
                    SourceRateLimiter.onResponseCode(source.id, detectedCode)
                }
                val isExpiredCdn = (detectedCode == 404 || detectedCode == 410) &&
                    !refreshedImageUrl &&
                    page.url.isNotBlank() &&
                    !page.imageUrl.isNullOrEmpty() &&
                    page.url != page.imageUrl
                if (isExpiredCdn && attempt < maxRetries) {
                    refreshedImageUrl = true
                    page.imageUrl = null
                    delay(400L)
                    continue
                }
                if (detectedCode == 429 || detectedCode == 401 || detectedCode == 403 || detectedCode == 404 || detectedCode == 410 || attempt >= maxRetries) {
                    page.status = Page.State.Error(e)
                    return
                }
                delay(600L * (1L shl attempt))
            }
        }
    }

    // EXH -->
    fun boostPage(page: ReaderPage) {
        if (scope.isActive && page.status == Page.State.Queue) {
            queue.offer(PriorityPage(page, 2))
        }
    }
    // EXH <--
}

/**
 * Data class used to keep ordering of pages in order to maintain priority.
 */
@OptIn(ExperimentalAtomicApi::class)
private class PriorityPage(
    val page: ReaderPage,
    val priority: Int,
) : Comparable<PriorityPage> {
    companion object {
        private val idGenerator = AtomicInt(0)
    }

    private val identifier = idGenerator.incrementAndFetch()

    override fun compareTo(other: PriorityPage): Int {
        val p = other.priority.compareTo(priority)
        return if (p != 0) p else identifier.compareTo(other.identifier)
    }
}
