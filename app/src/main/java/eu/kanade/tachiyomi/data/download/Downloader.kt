package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.ChapterRequestPolicy.downloadRequest
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import mihon.core.archive.CbzCrypto
import mihon.core.archive.ZipWriter
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@OptIn(DelicateCoroutinesApi::class)
class Downloader(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager = Injekt.get(),
    private val chapterCache: ChapterCache = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val xml: XML = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    // SY -->
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    // SY <--
) {

    /**
     * Store for persisting downloads across restarts.
     */
    private val store = DownloadStore(context)

    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    /**
     * Notifier for the downloader state and progress.
     */
    private val notifier by lazy { DownloadNotifier(context) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var downloaderJob: Job? = null

    // KMK -->
    private enum class QueueRestoration { Loading, Ready, Unavailable }

    private val queueRestoration = MutableStateFlow(QueueRestoration.Loading)

    suspend fun awaitQueueRestoration(): Boolean =
        queueRestoration.first { it != QueueRestoration.Loading } == QueueRestoration.Ready
    // KMK <--
    private var downloadGeneration = 0L
    private val retiringJobs = mutableListOf<Job>()

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = downloaderJob?.isActive ?: false

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    init {
        scope.launch {
            try {
                sourceManager.isInitialized.first { it }
                val restored = store.restore()
                synchronized(this@Downloader) {
                    val existing = queueState.value
                    val existingIds = existing.map { it.chapter.id }.toSet()
                    val downloads = store.currentEntries(restored).filter { it.chapter.id !in existingIds }
                    downloads.forEach { it.status = Download.State.QUEUE }
                    _queueState.value = downloads + existing
                    queueRestoration.value = QueueRestoration.Ready
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to restore download queue" }
                queueRestoration.value = QueueRestoration.Unavailable
            }
        }
    }

    /** Destructive background operations must also consider the persisted queue. */
    @Synchronized
    fun hasQueuedDownloads(mangaId: Long? = null): Boolean {
        if (queueRestoration.value != QueueRestoration.Ready || retiringJobs.any { !it.isCompleted }) return true
        return queueState.value.any { mangaId == null || it.manga.id == mangaId } || store.hasDownloads(mangaId)
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    @Synchronized
    fun start(): Boolean {
        if (isRunning || queueState.value.isEmpty() || queueRestoration.value == QueueRestoration.Loading) {
            return false
        }

        // KMK -->
        notifier.dismissPaused()
        // KMK <--

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        if (pending.isEmpty()) return false
        pending.forEach { if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE }

        isPaused = false

        launchDownloaderJob()

        return true
    }

    /**
     * Stops the downloader.
     */
    @Synchronized
    fun stop(reason: String? = null) {
        // KMK --> A network restriction leaves active chapters queued for WorkManager.
        if (reason != null) {
            pause()
            notifier.onWarning(reason)
            return
        }
        finishDownloads()
        DownloadJob.stop(context)
    }

    // A natural finish must let the owning WorkManager job return its actual result.
    private fun finishDownloads() {
        // KMK <--
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.ERROR }

        if (isPaused && queueState.value.isNotEmpty()) {
            notifier.onPaused()
        } else {
            notifier.onComplete()
        }

        isPaused = false
    }

    /**
     * Pauses the downloader
     */
    @Synchronized
    fun pause() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /**
     * Removes everything from the queue.
     */
    @Synchronized
    fun clearQueue() {
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        val generation = downloadGeneration
        retiringJobs.removeAll { it.isCompleted }
        val previousJobs = retiringJobs.toList()
        downloaderJob = scope.launch {
            // Cancellation alone does not guarantee that old provider I/O stopped.
            // Do not start another downloader until the retiring workers exit.
            previousJobs.joinAll()
            currentCoroutineContext().ensureActive()
            synchronized(this@Downloader) {
                if (generation != downloadGeneration) return@launch
                queueState.value.filter { it.status != Download.State.DOWNLOADED }
                    .forEach { it.status = Download.State.QUEUE }
            }
            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit().changes(),
            ) { a, b -> a to b }.transformLatest { (queue, parallelCount) ->
                while (true) {
                    val activeDownloads = queue.asSequence()
                        // Ignore completed downloads, leave them in the queue
                        .filter { it.status.value <= Download.State.DOWNLOADING.value }
                        .groupBy { it.source }
                        .toList()
                        .take(parallelCount)
                        .map { (_, downloads) -> downloads.first() }
                    emit(activeDownloads)

                    if (activeDownloads.isEmpty()) break
                    // Suspend until a download enters the ERROR state
                    val activeDownloadsErroredFlow =
                        combine(activeDownloads.map(Download::statusFlow)) { states ->
                            states.contains(Download.State.ERROR)
                        }.filter { it }
                    activeDownloadsErroredFlow.first()
                }
            }
                .distinctUntilChanged()

            // Use supervisorScope to cancel child jobs when the downloader job is cancelled
            supervisorScope {
                val downloadJobs = mutableMapOf<Download, Job>()

                activeDownloadsFlow.collectLatest { activeDownloads ->
                    val downloadJobsToStop = downloadJobs.filter { it.key !in activeDownloads }
                    downloadJobsToStop.forEach { (download, job) ->
                        // KMK --> Let a terminal worker report its result and retire the queue.
                        if (download.status != Download.State.ERROR && download.status != Download.State.DOWNLOADED) job.cancel()
                        // KMK <--
                        downloadJobs.remove(download)
                    }

                    val downloadsToStart = activeDownloads.filter { it !in downloadJobs }
                    downloadsToStart.forEach { download ->
                        downloadJobs[download] = launchDownloadJob(download, generation)
                    }
                }
            }
        }
    }

    private fun CoroutineScope.launchDownloadJob(download: Download, generation: Long) = launchIO {
        val worker = currentCoroutineContext()[Job]
        try {
            downloadChapter(download, generation)
            currentCoroutineContext().ensureActive()
            synchronized(this@Downloader) {
                if (generation != downloadGeneration || worker?.isActive != true) return@synchronized
                // KMK -->
                if (areAllDownloadsFinished()) {
                    finishDownloads()
                }
                // KMK <--
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            currentCoroutineContext().ensureActive()
            synchronized(this@Downloader) {
                if (generation != downloadGeneration || worker?.isActive != true) return@synchronized
                logcat(LogPriority.ERROR, e)
                notifier.onError(e.message)
                // KMK -->
                download.status = Download.State.ERROR
                finishDownloads()
                // KMK <--
            }
        }
    }

    /**
     * Destroys the downloader subscriptions, retaining unfinished jobs until
     * their provider and filesystem work really exits.
     */
    private fun cancelDownloaderJob() {
        downloadGeneration++
        retiringJobs.removeAll { it.isCompleted }
        downloaderJob?.let { job ->
            job.cancel()
            if (!job.isCompleted) retiringJobs += job
        }
        downloaderJob = null
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    @Synchronized
    fun queueChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean, smartAhead: Boolean = false) {
        val requested = chapters.filter { it.mangaId == manga.id }.distinctBy { it.id }
        if (requested.isEmpty()) return
        val source = sourceManager.get(manga.source) as? HttpSource ?: return
        if (source.id != manga.source || source.id == MERGED_SOURCE_ID) return

        val current = queueState.value
        val requestedIds = requested.map { it.id }.toSet()
        if (!smartAhead) {
            current.filter { it.manga.id == manga.id && it.chapter.id in requestedIds }
                .forEach { it.smartAheadOrigin = false }
            SmartAheadDownloadPlanner.unmarkAutoDownloaded(requestedIds)
        }

        val wasEmpty = current.isEmpty()
        val queuedIds = current.map { it.chapter.id }.toSet()
        val chaptersToQueue = requested.asSequence()
            .filter { it.id !in queuedIds }
            .filter {
                provider.findChapterDir(it.name, it.scanlator, it.url, manga.ogTitle, source) == null
            }
            .sortedByDescending { it.sourceOrder }
            .map { Download(source, manga, it).apply { smartAheadOrigin = smartAhead } }
            .toList()

        if (chaptersToQueue.isNotEmpty()) {
            addAllToQueue(chaptersToQueue)

            // Start downloader if needed
            if (autoStart && wasEmpty) {
                val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
                val maxDownloadsFromSource = queueState.value
                    .groupBy { it.source }
                    .filterKeys { it !is UnmeteredSource }
                    .maxOfOrNull { it.value.size }
                    ?: 0
                if (
                    queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                    maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                ) {
                    notifier.onWarning(
                        context.stringResource(
                            MR.strings.download_queue_size_warning,
                            context.stringResource(MR.strings.app_name),
                        ),
                        WARNING_NOTIF_TIMEOUT_MS,
                        NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                    )
                }
                DownloadJob.start(context)
            }
        }
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     */
    // KMK -->
    private suspend fun downloadChapter(download: Download, generation: Long) {
        val timing = TakimiTimings.begin(TakimiTimings.Metric.DOWNLOAD_CHAPTER)
        val reasons = if (timing != null) mutableMapOf<String, Int>() else null
        try {
            downloadChapterMeasured(download, generation, reasons)
            val outcome = when (download.status) {
                Download.State.DOWNLOADED -> "returned"
                Download.State.ERROR -> "worker_failure"
                else -> "unfinished"
            }
            TakimiTimings.finish(timing, outcome, download.pages?.size, reasonCounts = reasons?.takeIf { it.isNotEmpty() })
        } catch (e: CancellationException) {
            TakimiTimings.finish(timing, "cancelled")
            throw e
        } catch (e: Throwable) {
            TakimiTimings.finish(timing, "threw", reasonCounts = mapOf(ChapterRequestPolicy.reason(e) to 1))
            throw e
        }
    }

    private suspend fun downloadChapterMeasured(download: Download, generation: Long, reasons: MutableMap<String, Int>?) {
        // KMK <--
        currentCoroutineContext().ensureActive()
        // KMK -->
        if (download.source.id == MERGED_SOURCE_ID) return
        // KMK <--

        val mangaDir = provider.getMangaDir(/* SY --> */ download.manga.ogTitle /* SY <-- */, download.source).getOrElse { e ->
            // KMK -->
            reasons?.put("storage_directory", 1)
            // KMK <--
            download.status = Download.State.ERROR
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
            return
        }

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            // KMK -->
            reasons?.put("storage_space", 1)
            // KMK <--
            download.status = Download.State.ERROR
            notifier.onError(
                context.stringResource(MR.strings.download_insufficient_space),
                download.chapter.name,
                download.manga.title,
                download.manga.id,
            )
            return
        }

        val chapterDirname = provider.getChapterDirName(
            download.chapter.name,
            download.chapter.scanlator,
            download.chapter.url,
        )
        try {
            val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)
                ?: error("Cannot create temporary download directory")
            // If the page list already exists, start from the file
            val pageList = download.pages ?: run {
                // Otherwise, pull page list from network and add them to download object
                // KMK -->
                val pages = try {
                    downloadRequest(download.source.id) { download.source.getPageList(download.chapter.toSChapter()) }
                } catch (e: Exception) {
                    reasons?.put("page_list.${ChapterRequestPolicy.reason(e)}", 1)
                    throw e
                }

                if (pages.isEmpty()) {
                    reasons?.put("page_list.empty", 1)
                    // KMK <--
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page -> Page(index, page.url, page.imageUrl, page.uri) }
                download.pages = reIndexedPages
                reIndexedPages
            }

            val dataSaver = if (sourcePreferences.dataSaverDownloader().get()) {
                DataSaver(download.source, sourcePreferences)
            } else {
                DataSaver.NoOp
            }

            // KMK -->
            val existingPages = mutableMapOf<String, UniFile>()
            for (file in checkNotNull(tmpDir.listFiles()) { "Unable to read chapter directory" }) {
                val name = file.name ?: continue
                if (name.endsWith(".tmp")) {
                    check(file.delete()) { "Unable to remove unfinished page: $name" }
                    continue
                }
                val key = existingPageKey(name) ?: continue
                if (file.isFile) existingPages.putIfAbsent(key, file)
            }
            val digits = pageList.size.toString().length.coerceAtLeast(3)
            // KMK <--

            download.status = Download.State.DOWNLOADING

            // Start downloading images, consider we can have downloaded images already
            pageList.asFlow().flatMapMerge(concurrency = downloadPreferences.parallelPageLimit().get()) { page ->
                flow {
                    val filename = "%0${digits}d".format(Locale.ENGLISH, page.number)
                    val existing = existingPages[filename]?.takeIf { it.isFile }
                    if (existing == null && page.imageUrl.isNullOrEmpty()) {
                        page.status = Page.State.LoadPage
                        try {
                            page.imageUrl = downloadRequest(download.source.id) { download.source.getImageUrl(page) }
                        } catch (e: Throwable) {
                            if (e is CancellationException) throw e
                            page.status = Page.State.Error(e)
                        }
                    }

                    withIOContext { getOrDownloadImage(page, download, tmpDir, dataSaver, filename, existing) }
                    emit(page)
                }
                    .flowOn(Dispatchers.IO)
            }
                .collect {
                    // Do when page is downloaded.
                    notifier.onProgressChange(download)
                }

            // Do after download completes

            if (download.downloadedImages != pageList.size) {
                // KMK -->
                if (reasons != null) {
                    for (page in pageList) {
                        if (page.status == Page.State.Ready) continue
                        val error = (page.status as? Page.State.Error)?.error
                        val key = if (error != null) "image.${ChapterRequestPolicy.reason(error)}" else "image.incomplete"
                        reasons[key] = (reasons[key] ?: 0) + 1
                    }
                }
                // KMK <--
                download.status = Download.State.ERROR
                return
            }

            createComicInfoFile(
                tmpDir,
                download.manga,
                download.chapter,
                download.source,
            )

            val files = checkNotNull(tmpDir.listFiles()) { "Unable to verify downloaded pages" }.asList()
            val names = files.map { file ->
                check(file.isFile) { "Unexpected directory in downloaded chapter" }
                checkNotNull(file.name)
            }
            check(hasCompletePages(names, pageList.size)) { "Incomplete downloaded chapter" }
            currentCoroutineContext().ensureActive()
            // Only rename the directory if it's downloaded
            val archive = downloadPreferences.saveChaptersAsCBZ().get()
            val finalName = if (archive) "$chapterDirname.cbz" else chapterDirname
            check(mangaDir.findFile(finalName) == null) { "Download target already exists" }
            if (archive) {
                archiveChapter(mangaDir, chapterDirname, tmpDir, files)
            } else {
                DiskUtil.createNoMediaFile(tmpDir, context)
                check(tmpDir.renameTo(chapterDirname)) { "Failed to finalize downloaded chapter directory" }
            }
            val finalized = checkNotNull(mangaDir.findFile(finalName)) { "Finalized chapter not found" }
            check(if (archive) finalized.isFile else finalized.isDirectory) { "Invalid finalized artifact" }
            cache.addChapter(chapterDirname, mangaDir, download.manga)

            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (generation != downloadGeneration || queueState.value.none { it === download }) return
                if (download.smartAheadOrigin) {
                    SmartAheadDownloadPlanner.recordVerifiedCompletion(
                        SmartAheadCompletion(
                            chapterId = download.chapter.id,
                            mangaId = download.manga.id,
                            sourceId = download.manga.source,
                            mangaUrl = download.manga.url,
                            chapterUrl = download.chapter.url,
                            chapterName = download.chapter.name,
                            scanlator = download.chapter.scanlator,
                            completedAtMillis = System.currentTimeMillis(),
                            artifactUri = finalized.uri.toString(),
                            artifactName = finalized.name,
                        ),
                    )
                }
                // KMK --> Publish and retire together so neither a pause nor a concurrent finish can strand the persisted entry.
                download.status = Download.State.DOWNLOADED
                removeFromQueue(download)
                // KMK <--
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            currentCoroutineContext().ensureActive()
            // KMK -->
            if (reasons != null && reasons.isEmpty()) reasons["chapter.${ChapterRequestPolicy.reason(error)}"] = 1
            // KMK <--
            logcat(LogPriority.ERROR, error)
            download.status = Download.State.ERROR
            notifier.onError(error.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(
        page: Page,
        download: Download,
        tmpDir: UniFile,
        dataSaver: DataSaver,
        filename: String,
        imageFile: UniFile?,
    ) {
        if (imageFile == null && page.imageUrl.isNullOrEmpty()) return
        try {
            // If the image is already downloaded, do nothing. Otherwise download from network
            val file = when {
                imageFile != null -> imageFile
                chapterCache.isImageInCache(page.imageUrl!!) ->
                    copyImageFromCache(chapterCache.getImageFile(page.imageUrl!!), tmpDir, filename)
                        ?: downloadImage(page, download.source, tmpDir, filename, dataSaver)
                else -> downloadImage(page, download.source, tmpDir, filename, dataSaver)
            }

            // When the page is ready, set page path, progress (just in case) and status
            page.uri = splitTallImageIfNeeded(tmpDir, file, filename).uri
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String,
        dataSaver: DataSaver,
    ): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        // KMK -->
        val started = android.os.SystemClock.elapsedRealtime()
        var refreshedUrl = false
        val (file, extension) = flow {
            val staged = downloadRequest(source.id) {
                source.getImage(page, dataSaver).use { response ->
                    if (!response.isSuccessful) throw HttpException(response.code)
                    val tmp = checkNotNull(tmpDir.createFile("$filename.tmp"))
                    try {
                        response.body.source().saveTo(tmp.openOutputStream())
                        tmp to getImageExtension(response, tmp)
                    } catch (e: Exception) {
                        tmp.delete()
                        throw e
                    }
                }
            }
            emit(staged)
        }
            // Retry 3 times, waiting 2, 4 and 8 seconds between attempts.
            .retryWhen { cause, attempt ->
                if (cause is CancellationException) throw cause
                currentCoroutineContext().ensureActive()
                if (cause !is Exception || attempt >= 3) return@retryWhen false
                val retry = ChapterRequestPolicy.imageRetry(
                    SourceFailureSignal.from(cause),
                    android.os.SystemClock.elapsedRealtime() - started,
                    canRefreshUrl = !refreshedUrl && page.url.isNotBlank() && page.url != page.imageUrl,
                )
                if (retry == ChapterRequestPolicy.Retry.STOP) return@retryWhen false
                delay((2L shl attempt.toInt()) * 1000)
                if (retry == ChapterRequestPolicy.Retry.REFRESH_URL || source.isEhBasedSource()) {
                    val fresh = downloadRequest(source.id) { source.getImageUrl(page) }
                    if (fresh.isBlank() || (retry == ChapterRequestPolicy.Retry.REFRESH_URL && fresh == page.imageUrl)) return@retryWhen false
                    page.imageUrl = fresh
                    refreshedUrl = true
                }
                true
            }
            .first()
        return finalizePageFile(file, "$filename.$extension")
        // KMK <--
    }

    /**
     * Copies the image from cache to file in tmpDir.
     *
     * @param cacheFile the file from cache.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private fun copyImageFromCache(cacheFile: File, tmpDir: UniFile, filename: String): UniFile? {
        // KMK -->
        val extension = ImageUtil.findImageType { cacheFile.inputStream() }?.extension ?: return null
        val tmpFile = checkNotNull(tmpDir.createFile("$filename.tmp"))
        try {
            cacheFile.inputStream().use { input ->
                tmpFile.openOutputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
        // DiskLruCache owns this entry. The reader may still have a stream factory pointing to it.
        return finalizePageFile(tmpFile, "$filename.$extension")
        // KMK <--
    }

    // KMK -->
    private fun finalizePageFile(file: UniFile, name: String): UniFile {
        check(file.renameTo(name) && file.name == name) { "Failed to finalize downloaded page: $name" }
        return file
    }
    // KMK <--

    /**
     * Returns the extension of the downloaded image from the network response, or if it's null,
     * analyze the file. If everything fails, assume it's a jpg.
     *
     * @param response the network response of the image.
     * @param file the file where the image is already downloaded.
     */
    private fun getImageExtension(response: Response, file: UniFile): String {
        val mime = response.body.contentType()?.run { if (type == "image") "image/$subtype" else null }
        return ImageUtil.getExtensionFromMimeType(mime) { file.openInputStream() }
    }

    private fun splitTallImageIfNeeded(tmpDir: UniFile, imageFile: UniFile, filenamePrefix: String): UniFile {
        if (!downloadPreferences.splitTallImages().get()) return imageFile
        if (imageFile.name == "${filenamePrefix}__001.jpg") return imageFile

        return try {
            ImageUtil.splitTallImage(
                tmpDir,
                imageFile,
                filenamePrefix,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to split downloaded image" }
            imageFile
        }
    }

    /**
     * Archive the chapter pages as a CBZ.
     */
    private suspend fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
        files: List<UniFile>,
    ) {
        // SY -->
        val encrypt = CbzCrypto.getPasswordProtectDlPref() && CbzCrypto.isPasswordSet()
        // SY <--

        val zip = mangaDir.createFile("$dirname.cbz$TMP_DIR_SUFFIX")
        if (zip?.isFile != true) throw Exception("Failed to create CBZ file for downloaded chapter")
        ZipWriter(context, zip, /* SY --> */ encrypt /* SY <-- */).use { writer ->
            files.forEach { file ->
                currentCoroutineContext().ensureActive()
                writer.write(file)
            }
        }
        currentCoroutineContext().ensureActive()
        check(mangaDir.findFile("$dirname.cbz") == null) { "Download target already exists" }
        check(zip.renameTo("$dirname.cbz")) { "Failed to finalize CBZ archive" }
        val published = mangaDir.findFile("$dirname.cbz")
        check(published?.isFile == true && published.uri == zip.uri) { "Finalized CBZ not found" }
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file inside the given directory.
     */
    private suspend fun createComicInfoFile(
        dir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val urls = getTracks.await(manga.id)
            .mapNotNull { track ->
                track.remoteUrl.takeUnless { url -> url.isBlank() }?.trim()
            }
            .plus(source.getChapterUrl(chapter.toSChapter()).trim())
            .distinct()

        val comicInfo = getComicInfo(
            manga,
            chapter,
            urls,
            categories,
            source.name,
        )

        // Remove the old file
        dir.findFile(COMIC_INFO_FILE)?.delete()
        dir.createFile(COMIC_INFO_FILE)!!.openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Completed workers remove their own persisted entry before the last worker stops the queue.
     */
    // KMK -->
    private fun areAllDownloadsFinished(): Boolean = queueState.value.all { it.status == Download.State.ERROR }
    // KMK <--

    @Synchronized
    private fun addAllToQueue(downloads: List<Download>) {
        val current = queueState.value
        val ids = current.map { it.chapter.id }.toSet()
        val added = downloads.distinctBy { it.chapter.id }.filter { it.chapter.id !in ids }
        if (added.isEmpty()) return
        store.addAll(added)
        added.forEach { it.status = Download.State.QUEUE }
        _queueState.value = current + added
    }

    @Synchronized
    private fun removeFromQueue(download: Download) {
        val current = queueState.value
        // A cancelled worker must not remove a later instance for the same chapter.
        if (current.none { it === download }) return
        store.remove(download)
        markRemoved(download)
        _queueState.value = current.filterNot { it === download }
    }

    private fun markRemoved(download: Download) {
        if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
            download.status = Download.State.NOT_DOWNLOADED
        }
    }

    private inline fun removeVisibleIf(predicate: (Download) -> Boolean) {
        val current = queueState.value
        val removed = current.filter(predicate)
        removed.forEach(::markRemoved)
        _queueState.value = current.filterNot(predicate)
    }

    // KMK -->
    @Synchronized
    internal fun cancelSelection(requested: List<Download>, wholeSeries: Boolean) {
        val current = queueState.value
        val byId = requested.associateBy { it.chapter.id }
        val selected = current.filter { byId[it.chapter.id] === it }
        if (selected.isEmpty()) return
        val removed = if (wholeSeries) {
            val seriesIds = selected.mapTo(mutableSetOf()) { it.manga.id }
            current.filter { it.manga.id in seriesIds }
        } else {
            selected
        }
        val wasRunning = isRunning
        if (wasRunning) pause()
        store.removeAll(removed)
        val ids = removed.mapTo(mutableSetOf()) { it.chapter.id }
        removeVisibleIf { it.chapter.id in ids }
        if (wasRunning) {
            if (queueState.value.isEmpty()) stop() else start()
        }
    }

    @Synchronized
    internal fun interruptForReader(chapterId: Long): RestoredDownload? {
        val download = queueState.value.firstOrNull { it.chapter.id == chapterId } ?: return null
        val entry = store.holdForReader(download) ?: return null
        val wasRunning = isRunning
        if (wasRunning) pause()
        removeVisibleIf { it === download }
        if (wasRunning) {
            if (queueState.value.isEmpty()) stop() else start()
        }
        return entry
    }

    @Synchronized
    internal fun resumeReaderHolds(entries: List<RestoredDownload>): Boolean =
        prioritizeDownloads(store.releaseReaderHolds(entries))

    internal fun discardReaderHold(entry: RestoredDownload) = store.discardReaderHold(entry)
    // KMK <--

    @Synchronized
    fun removeFromQueue(chapters: List<Chapter>) {
        val owners = chapters.associate { it.id to it.mangaId }
        store.removeChapters(chapters)
        removeVisibleIf { owners[it.chapter.id] == it.manga.id }
    }

    @Synchronized
    fun removeFromQueue(manga: Manga) {
        store.removeManga(manga.id)
        removeVisibleIf { it.manga.id == manga.id }
    }

    @Synchronized
    private fun internalClearQueue() {
        store.clear()
        queueState.value.forEach(::markRemoved)
        _queueState.value = emptyList()
    }

    // KMK -->
    @Synchronized
    internal fun reorderQueue(order: (List<Download>) -> List<Download>) {
        val current = queueState.value
        replaceQueue(current, order(current))
    }
    // KMK <--

    /** Explicitly enqueue or promote downloads, rather than treating a UI snapshot as new work. */
    @Synchronized
    fun prioritizeDownloads(downloads: List<Download>): Boolean {
        if (downloads.isEmpty()) return false
        val current = queueState.value
        val byId = current.associateBy { it.chapter.id }
        val promoted = downloads.filter { it.chapter.mangaId == it.manga.id && it.source.id == it.manga.source }
            .distinctBy { it.chapter.id }
            .mapNotNull { requested ->
                val live = byId[requested.chapter.id]
                if (live == null) {
                    requested.takeIf { sourceManager.get(it.manga.source) === it.source }
                } else {
                    live.takeIf { it.manga.id == requested.manga.id && it.chapter.url == requested.chapter.url }
                }
            }
        if (promoted.isEmpty()) return false
        promoted.forEach { it.smartAheadOrigin = false }
        SmartAheadDownloadPlanner.unmarkAutoDownloaded(promoted.map { it.chapter.id })
        val ids = promoted.map { it.chapter.id }.toSet()
        replaceQueue(current, promoted + current.filter { it.chapter.id !in ids })
        return true
    }

    private fun replaceQueue(current: List<Download>, next: List<Download>) {
        if (current.size == next.size && current.indices.all { current[it] === next[it] }) return
        val wasRunning = isRunning
        pause()
        store.replaceVisible(current, next)
        current.forEach(::markRemoved)
        next.forEach { it.status = Download.State.QUEUE }
        _queueState.value = next
        if (wasRunning) start()
    }

    companion object {
        // KMK -->
        internal fun hasCompletePages(names: List<String>, pageCount: Int): Boolean {
            if (pageCount <= 0) return false
            val digits = pageCount.toString().length.coerceAtLeast(3)
            val parts = mutableMapOf<Int, MutableSet<Int>>()
            for (name in names) {
                if (name == COMIC_INFO_FILE || name == NOMEDIA_FILE) continue
                val prefix = name.take(digits)
                if (prefix.length != digits || !prefix.all { it in '0'..'9' }) return false
                val page = prefix.toIntOrNull() ?: return false
                if (page !in 1..pageCount) return false
                val suffix = name.substring(digits)
                val part = when {
                    suffix.startsWith("__") && suffix.endsWith(".jpg") -> {
                        val number = suffix.removePrefix("__").removeSuffix(".jpg")
                        val index = number.toIntOrNull() ?: return false
                        if (index <= 0 || number != index.toString().padStart(3, '0')) return false
                        index
                    }
                    suffix.startsWith('.') && suffix.length > 1 && suffix != ".tmp" -> 0
                    else -> return false
                }
                if (!parts.getOrPut(page) { mutableSetOf() }.add(part)) return false
            }
            return parts.size == pageCount && parts.values.all { segments ->
                if (0 in segments) segments.size == 1 else segments.max() == segments.size
            }
        }

        internal fun existingPageKey(name: String): String? {
            val stem = when {
                name.endsWith("__001.jpg") -> name.removeSuffix("__001.jpg")
                name.endsWith(".tmp") || '.' !in name -> return null
                else -> name.substringBefore('.')
            }
            return stem.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }
        }
        // KMK <--
        const val TMP_DIR_SUFFIX = "_tmp"
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024
