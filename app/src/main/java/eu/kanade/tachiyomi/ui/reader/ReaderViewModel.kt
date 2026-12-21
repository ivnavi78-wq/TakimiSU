package eu.kanade.tachiyomi.ui.reader

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.ColorInt
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.RestoredDownload
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderModeChoice
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.setting.resolveReaderMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.R2LPagerViewer
import eu.kanade.tachiyomi.util.chapter.filterDownloaded
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.MAX_FILE_NAME_BYTES
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import exh.metadata.metadata.RaisedSearchMetadata
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import exh.source.isEhBasedManga
import exh.util.mangaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/**
 * Presenter used by the activity to perform background operations.
 */
class ReaderViewModel @JvmOverloads constructor(
    private val savedState: SavedStateHandle,
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val imageSaver: ImageSaver = Injekt.get(),
    val readerPreferences: ReaderPreferences = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val trackPreferences: TrackPreferences = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val upsertHistory: UpsertHistory = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val setMangaViewerFlags: SetMangaViewerFlags = Injekt.get(),
    private val getIncognitoState: GetIncognitoState = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    // SY -->
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private val uiPreferences: UiPreferences = Injekt.get(),
    private val getFlatMetadataById: GetFlatMetadataById = Injekt.get(),
    private val getMergedMangaById: GetMergedMangaById = Injekt.get(),
    private val getMergedReferencesById: GetMergedReferencesById = Injekt.get(),
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId = Injekt.get(),
    // SY <--
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val eventChannel = Channel<Event>()
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    val currentChapter: Chapter?
        get() = state.value.currentChapter?.chapter?.toDomainChapter()

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The visible page index of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterPageIndex = savedState.get<Int>("page_index") ?: -1
        set(value) {
            savedState["page_index"] = value
            field = value
        }

    // KMK -->
    fun handleDownloadAction(chapter: Chapter, action: ChapterDownloadAction) {
        when (action) {
            ChapterDownloadAction.START -> downloadChapter(chapter)
            ChapterDownloadAction.START_NOW -> viewModelScope.launch { downloadManager.startDownloadNow(chapter.id) }
            ChapterDownloadAction.CANCEL -> cancelDownload(chapter.id)
            ChapterDownloadAction.DELETE -> deleteChapter(chapter)
        }
    }

    /**
     * @param chapter the chapter to download.
     */
    private fun downloadChapter(chapter: Chapter) {
        viewModelScope.launch {
            val manga = manga?.let {
                if (it.source == MERGED_SOURCE_ID) {
                    state.value.mergedManga?.get(chapter.mangaId) ?: return@launch
                } else {
                    it
                }
            } ?: return@launch
            downloadManager.downloadChapters(manga, listOf(chapter))
            downloadManager.startDownloads()
        }
    }

    private fun cancelDownload(chapterId: Long) {
        interruptedDownloads.remove(chapterId)?.let(downloadManager::discardReaderHold)
        viewModelScope.launch {
            val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return@launch
            downloadManager.cancelQueuedDownloads(listOf(activeDownload))
            // TODO: updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
        }
    }

    private fun deleteChapter(chapter: Chapter) {
        interruptedDownloads.remove(chapter.id)?.let(downloadManager::discardReaderHold)
        viewModelScope.launchNonCancellable {
            try {
                val manga = if (manga?.source == MERGED_SOURCE_ID) {
                    state.value.mergedManga?.get(chapter.mangaId) ?: return@launchNonCancellable
                } else {
                    manga ?: return@launchNonCancellable
                }
                val source = sourceManager.get(manga.source) ?: return@launchNonCancellable
                downloadManager.deleteChapters(
                    listOf(chapter),
                    manga,
                    source,
                    ignoreCategoryExclusion = true,
                )
//                // KMK -->
//                if (source.isLocal()) {
//                    // TODO: Refresh chapters state for Local source
//                    fetchChaptersFromSource()
//                }
//                // KMK <--
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }
    // KMK <--

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    // KMK --> Only Main issues and publishes chapter navigation requests.
    private var chapterRequest = 0L
    private var pendingSwipe: ReaderChapter? = null

    private fun beginNavigation(swipe: ReaderChapter? = null): Long {
        pendingSwipe = swipe
        if (swipe != null) mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        return ++chapterRequest
    }
    // KMK <--

    /**
     * The time the chapter was started reading
     */
    private data class ReadTimer(val chapterId: Long, val startedAt: Long)
    private val chapterReadStartTime = AtomicReference<ReadTimer?>(null)
    private var readerResumed = false

    // KMK -->
    private val interruptedDownloads = java.util.Collections.synchronizedMap(linkedMapOf<Long, RestoredDownload>())
    // KMK <--

    private val unfilteredChapterList by lazy {
        val manga = manga!!
        runBlocking {
            // KMK -->
            if (manga.source == MERGED_SOURCE_ID) {
                getMergedChaptersByMangaId.await(manga.id, dedupe = false, applyFilter = false)
            } else {
                getChaptersByMangaId.await(manga.id, applyFilter = false)
            }
            // KMK <--
        }
    }

    /**
     * Chapter list for the active manga. It's retrieved lazily and should be accessed for the first
     * time in a background thread to avoid blocking the UI.
     */
    private val chapterList by lazy {
        val manga = manga!!
        // SY -->
        val (chapters, mangaMap) = runBlocking {
            if (manga.source == MERGED_SOURCE_ID) {
                getMergedChaptersByMangaId.await(manga.id, applyFilter = true) to
                    state.value.mergedManga
            } else {
                getChaptersByMangaId.await(manga.id, applyFilter = true) to null
            }
        }
        fun isChapterDownloaded(chapter: Chapter): Boolean {
            val chapterManga = mangaMap?.get(chapter.mangaId) ?: manga
            return downloadManager.isChapterDownloaded(
                chapterName = chapter.name,
                chapterScanlator = chapter.scanlator,
                chapterUrl = chapter.url,
                mangaTitle = chapterManga.ogTitle,
                sourceId = chapterManga.source,
            )
        }
        // SY <--

        val selectedChapter = (chapters + unfilteredChapterList).find { it.id == chapterId }
            ?: error("Requested chapter of id $chapterId not found in chapter list")

        val bridgePart = eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.isBridgeManga(manga.id) &&
            tachiyomi.domain.chapter.service.ChapterIdentity.identify(selectedChapter.name, selectedChapter.chapterNumber).kind ==
            tachiyomi.domain.chapter.service.ChapterIdentity.Kind.PART
        val chaptersForReader = when {
            bridgePart -> (
                chapters + unfilteredChapterList.filter {
                    it.mangaId == selectedChapter.mangaId && it.scanlator == selectedChapter.scanlator
                }
                ).distinctBy { it.id }
            (readerPreferences.skipRead().get() || readerPreferences.skipFiltered().get()) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        readerPreferences.skipRead().get() && it.read -> true
                        readerPreferences.skipFiltered().get() -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                // SY -->
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_DOWNLOADED &&
                                        !isChapterDownloaded(it)
                                    ) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_NOT_DOWNLOADED &&
                                        isChapterDownloaded(it)
                                    ) ||
                                // SY <--
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark)
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        chaptersForReader
            .sortedWith(getChapterSort(manga, sortDescending = false))
            .run {
                if (bridgePart) return@run this
                val skipByPin = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
                    .getBoolean(eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.SKIP_DUPE_BY_PIN_PREF_KEY, true)
                    .get()
                val preferred = if (skipByPin) {
                    eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.filterByPinnedScanlator(
                        mangaId = manga.id,
                        chapters = this,
                        selectedChapterId = selectedChapter.id,
                        chapterId = { it.id },
                        chapterNumber = { it.chapterNumber },
                        scanlator = { it.scanlator },
                        isRead = { it.read },
                    )
                } else {
                    this
                }
                if (readerPreferences.skipDupe().get()) {
                    preferred.removeDuplicates(selectedChapter)
                } else {
                    preferred
                }
            }
            .run {
                if (basePreferences.downloadedOnly().get()) {
                    filterDownloaded(manga, mangaMap)
                } else {
                    this
                }
            }
            .map { it.toDbChapter() }
            .map(::ReaderChapter)
    }

    val incognitoMode: Boolean by lazy { getIncognitoState.await(manga?.source) }
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileReading().get()

    init {
        // To save state
        state.map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            // SY -->
            .drop(1) // allow the loader to set the first page and chapter id
            // SY <-
            .onEach { currentChapter ->
                if (chapterPageIndex >= 0) {
                    // Restore from SavedState
                    currentChapter.requestedPage = chapterPageIndex
                } else if (!currentChapter.chapter.read) {
                    currentChapter.requestedPage = currentChapter.chapter.last_page_read
                }
                chapterId = currentChapter.chapter.id!!
            }
            .launchIn(viewModelScope)

        // SY -->
        state.mapLatest { it.ehAutoscrollFreq }
            .distinctUntilChanged()
            .drop(1)
            .onEach { text ->
                // KMK -->
                val parsed = text.toFloatOrNull()
                if (parsed == null || intervalMillis(parsed) == null) {
                    readerPreferences.autoscrollInterval().set(-1f)
                    mutableState.update { it.copy(isAutoScrollEnabled = false, autoScroll = false) }
                } else {
                    readerPreferences.autoscrollInterval().set(parsed)
                    mutableState.update { it.copy(isAutoScrollEnabled = true) }
                }
                // KMK <--
            }
            .launchIn(viewModelScope)
        // SY <--
    }

    override fun onCleared() {
        // KMK -->
        chapterRequest++
        state.value.viewerChapters?.unref()
        val pending = synchronized(interruptedDownloads) {
            interruptedDownloads.values.toList().also { interruptedDownloads.clear() }
        }
        if (pending.isNotEmpty()) downloadManager.resumeReaderHolds(pending)
        // KMK <--
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onActivityFinish() {
        deletePendingChapters()
    }

    /**
     * Whether this presenter is initialized yet.
     */
    fun needsInit(): Boolean {
        return manga == null
    }

    // KMK --> One initial request per reader session, including across Activity recreation.
    internal data class InitialFailure(
        val error: Throwable,
        val mangaId: Long,
        val chapterId: Long,
        val requestedPage: Int?,
    )

    private var initialLoadStarted = false
    private val mutableInitialFailure = MutableStateFlow<InitialFailure?>(null)
    internal val initialFailure = mutableInitialFailure.asStateFlow()

    internal fun clearInitialFailure() {
        mutableInitialFailure.value = null
    }

    @androidx.annotation.MainThread
    internal fun openInitialChapter(mangaId: Long, chapterId: Long, page: Int?) {
        if (initialLoadStarted) return
        initialLoadStarted = true
        viewModelScope.launch {
            val result = init(mangaId, chapterId, page)
            if (result.getOrDefault(false)) return@launch
            val error = result.exceptionOrNull() ?: IllegalStateException("Unknown err")
            if (error.readerCooldown() != null) {
                logcat(LogPriority.INFO) { "Reader request deferred by cooldown" }
            } else if (error.cause is eu.kanade.tachiyomi.ui.reader.loader.PageListFailure) {
                // KMK --> A missing page list is not evidence that the title has moved.
                logcat(LogPriority.WARN) { "Reader could not obtain the chapter page list" }
                // KMK <--
            } else {
                logcat(LogPriority.ERROR, error)
                error.message?.takeIf { it.isNotBlank() }?.let {
                    eu.kanade.tachiyomi.ui.manga.SourceRadar.markBrokenError(mangaId, it)
                }
            }
            mutableInitialFailure.value = InitialFailure(error, mangaId, chapterId, page)
        }
    }
    // KMK <--

    /**
     * Initializes this presenter with the given [mangaId] and [initialChapterId]. This method will
     * fetch the manga from the database and initialize the initial chapter.
     */
    suspend fun init(mangaId: Long, initialChapterId: Long /* SY --> */, page: Int?/* SY <-- */): Result<Boolean> {
        if (!needsInit()) return Result.success(true)
        return withIOContext {
            try {
                val manga = getManga.await(mangaId)
                if (manga != null) {
                    // TakimiSU v2.1 -->
                    eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner.recordMangaOpened(
                        eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.resolvePrimaryMangaId(manga.id),
                    )
                    // TakimiSU v2.1 <--
                    // SY -->
                    sourceManager.isInitialized.first { it }
                    val source = sourceManager.getOrStub(manga.source)
                    val metadataSource = source.getMainSource<MetadataSource<*, *>>()
                    val metadata = if (metadataSource != null) {
                        getFlatMetadataById.await(mangaId)?.raise(metadataSource.metaClass)
                    } else {
                        null
                    }
                    val mergedReferences = if (source is MergedSource) {
                        // KMK -->
                        getMergedReferencesById.await(manga.id)
                        // KMK <--
                    } else {
                        emptyList()
                    }
                    val mergedManga = if (source is MergedSource) {
                        // KMK -->
                        getMergedMangaById.await(manga.id).associateBy { it.id }
                        // KMK <--
                    } else {
                        null
                    }
                    val relativeTime = uiPreferences.relativeTime().get()
                    val autoScrollFreq = readerPreferences.autoscrollInterval().get().takeIf { intervalMillis(it) != null } ?: -1f
                    // SY <--
                    mutableState.update {
                        it.copy(
                            manga = manga,
                            // KMK -->
                            readerSourceName = source.name,
                            // KMK <--
                            // SY -->
                            meta = metadata,
                            mergedManga = mergedManga,
                            dateRelativeTime = relativeTime,
                            ehAutoscrollFreq = if (autoScrollFreq == -1f) {
                                ""
                            } else {
                                autoScrollFreq.toString()
                            },
                            isAutoScrollEnabled = autoScrollFreq != -1f,
                            // SY <--
                        )
                    }
                    if (chapterId == -1L) chapterId = initialChapterId

                    val context = Injekt.get<Application>()
                    // val source = sourceManager.getOrStub(manga.source)
                    loader = ChapterLoader(
                        context = context,
                        downloadManager = downloadManager,
                        manga = manga,
                        source = source,
                        // SY -->
                        sourceManager = sourceManager,
                        readerPrefs = readerPreferences,
                        mergedReferences = mergedReferences,
                        mergedManga = mergedManga,
                        // SY <--
                    )

                    loadChapter(
                        loader!!,
                        chapterList.first { chapterId == it.chapter.id },
                        // SY -->
                        page,
                        // SY <--
                    )
                    Result.success(true)
                } else {
                    // Unlikely but okay
                    Result.success(false)
                }
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                Result.failure(e)
            }
        }
    }

    // SY -->
    fun getChapters(): List<ReaderChapterItem> {
        // KMK -->
        val manga = manga ?: return emptyList()
        val mangaList = state.value.mergedManga?.takeIf { it.isNotEmpty() } ?: mapOf(manga.id to manga)
        // KMK <--

        val currentChapter = getCurrentChapter()

        return chapterList.map {
            ReaderChapterItem(
                chapter = it.chapter.toDomainChapter()!!,
                // KMK -->
                manga = mangaList[it.chapter.manga_id] ?: manga,
                // KMK <--
                isCurrent = it.chapter.id == currentChapter?.chapter?.id,
                dateFormat = UiPreferences.dateFormat(uiPreferences.dateFormat().get()),
            )
        }
    }
    // SY <--

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        chapter: ReaderChapter,
        // SY -->
        page: Int? = null,
        // SY <--
        // KMK -->
        request: Long? = null,
    ): Boolean = chapter.withLoadReference {
        // KMK <--
        // KMK --> Only a foreground open may refresh a stale extension entry. Preloads stay passive.
        loader.loadChapter(chapter, page, foreground = true)
        // KMK <--

        val chapterPos = chapterList.indexOf(chapter)
        val newChapters = ViewerChapters(
            chapter,
            chapterList.getOrNull(chapterPos - 1),
            chapterList.getOrNull(chapterPos + 1),
        )

        var previousSession: HistoryUpdate? = null
        try {
            withUIContext {
                if (request != null && request != chapterRequest) return@withUIContext false
                previousSession = takeReadSession()
                // KMK -->
                // Queue mutations and reference counting must run once even if StateFlow retries its update.
                chapter.chapter.id?.let { id ->
                    downloadManager.interruptForReader(id)?.let { interruptedDownloads[id] = it }
                }
                val previousChapters = state.value.viewerChapters
                newChapters.ref()
                mutableState.update {
                    it.copy(
                        viewerChapters = newChapters,
                        bookmarked = newChapters.currChapter.chapter.bookmark,
                    )
                }
                previousChapters?.unref()
                // KMK <--
                startReadTimerIfResumed()
                true
            }
        } finally {
            previousSession?.let { session ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    saveReadSession(session)
                }
            }
        }
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    // KMK -->
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return
        if (pendingSwipe === chapter) return
        val request = beginNavigation(chapter)
        viewModelScope.launch {
            try {
                val published = withIOContext { loadChapter(loader, chapter, request = request) }
                if (!published || chapterRequest != request) return@launch
                val mangaId = manga?.id ?: return@launch
                withIOContext {
                    val pins = eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
                    if (Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
                            .getBoolean(pins.AUTO_PIN_ENABLED_PREF_KEY, true).get()
                    ) {
                        pins.recordLastReadScanlator(mangaId, chapter.chapter.scanlator)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            } finally {
                if (request == chapterRequest) pendingSwipe = null
            }
        }
    }

    fun loadNewChapterFromDialog(chapter: Chapter) {
        val request = beginNavigation()
        viewModelScope.launch {
            val selected = withIOContext { chapterList.firstOrNull { it.chapter.id == chapter.id } }
            if (request == chapterRequest && selected != null) loadAdjacent(selected, request)
        }
    }

    private suspend fun loadAdjacent(chapter: ReaderChapter, request: Long = beginNavigation()): Boolean {
        val loader = loader ?: return false
        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        return try {
            val published = withIOContext { loadChapter(loader, chapter, request = request) }
            published && request == chapterRequest && getCurrentChapter() === chapter
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        } finally {
            if (request == chapterRequest) mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
    }

    suspend fun preload(chapter: ReaderChapter) {
        // ChapterLoader already selects the current download or HTTP source on each new attempt.
        if (chapter.state != ReaderChapter.State.Wait && chapter.state !is ReaderChapter.State.Error) return
        val loader = loader ?: return
        try {
            loader.loadChapter(chapter)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val active = state.value.viewerChapters ?: return
        if (chapter.state is ReaderChapter.State.Loaded && (active.prevChapter === chapter || active.nextChapter === chapter)) {
            eventChannel.trySend(Event.ReloadViewerChapters)
        }
    }
    // KMK <--

    // KMK -->
    fun onViewerLoaded(viewer: Viewer, choice: ReaderModeChoice) {
        mutableState.update { it.copy(viewer = viewer, modeChoice = choice) }
    }
    // KMK <--

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    fun onPageSelected(page: ReaderPage, currentPageText: String /* SY --> */, hasExtraPage: Boolean /* SY <-- */) {
        // InsertPage doesn't change page progress
        if (page is InsertPage) {
            return
        }

        // SY -->
        // KMK --> Publish a consistent position on the viewer thread, before dispatching persistence.
        mutableState.update { it.copy(currentPageText = currentPageText, currentPage = page.number) }
        // KMK <--
        // SY <--

        val selectedChapter = page.chapter
        val pages = selectedChapter.pages ?: return
        // KMK --> A slow IO coroutine must not rewind the viewer or its saved state.
        selectedChapter.requestedPage = page.index
        chapterPageIndex = page.index
        // KMK <--

        // Save last page read and mark as read if needed
        viewModelScope.launchNonCancellable {
            updateChapterProgress(selectedChapter, page/* SY --> */, hasExtraPage/* SY <-- */)
        }

        if (selectedChapter != getCurrentChapter()) {
            loadNewChapter(selectedChapter)
        } else if (pendingSwipe != null && pendingSwipe !== selectedChapter) {
            // Returning to the still-active chapter invalidates a slower swipe across its edge.
            beginNavigation()
        }

        val inDownloadRange = page.number.toDouble() / pages.size > 0.25
        if (inDownloadRange) {
            downloadNextChapters()
        }

        // TakimiSU --> Preload next chapter early so transition is seamless
        val nearEnd = pages.size >= 3 && (
            (pages.size - page.number) <= 3 ||
                page.number.toDouble() / pages.size >= 0.75
            )
        if (nearEnd) {
            val nextChapter = state.value.viewerChapters?.nextChapter
            if (nextChapter != null && nextChapter.state is ReaderChapter.State.Wait) {
                val prefStore = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
                if (prefStore.getBoolean(TakimiReaderSession.PRELOAD_NEXT_CHAPTER_PREF_KEY, true).get()) {
                    viewModelScope.launchIO {
                        preload(nextChapter)
                    }
                }
            }
        }
        // TakimiSU <--

        eventChannel.trySend(Event.PageChanged)
    }

    private fun downloadNextChapters() {
        if (downloadAheadAmount == 0) return
        val manga = manga ?: return

        // Only download ahead if current + next chapter is already downloaded too to avoid jank
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter = state.value.viewerChapters?.nextChapter?.chapter ?: return

        // KMK -->
        val mangas = state.value.mergedManga ?: mapOf(manga.id to manga)
        val nextChapterManga = mangas[nextChapter.manga_id] ?: return
        // KMK <--

        viewModelScope.launchIO {
            val isNextChapterDownloaded = downloadManager.isChapterDownloaded(
                nextChapter.name,
                nextChapter.scanlator,
                nextChapter.url,
                // KMK -->
                nextChapterManga.ogTitle,
                nextChapterManga.source,
                // KMK <--
            )
            if (!isNextChapterDownloaded) return@launchIO

            val chaptersToDownload = getNextChapters.await(manga.id, nextChapter.id!!).run {
                if (readerPreferences.skipDupe().get()) {
                    removeDuplicates(nextChapter.toDomainChapter()!!)
                } else {
                    this
                }
            }.take(downloadAheadAmount)

            // KMK -->
            chaptersToDownload.groupBy { it.mangaId }.forEach { (mangaId, chapters) ->
                val chapterManga = mangas[mangaId] ?: return@forEach
                downloadManager.downloadChapters(
                    chapterManga,
                    chapters,
                )
            }
            // KMK <--
        }
    }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete.
     *
     * This deletes chapters from reading list (filtered, unduplicated if any set).
     *
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots().get()
        if (removeAfterReadSlots == -1) return

        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        // If chapter is completely read, no need to download it
        currentChapter.chapter.id?.let(interruptedDownloads::remove)?.let(downloadManager::discardReaderHold)

        if (chapterToDelete != null) {
            enqueueDeleteReadChapters(chapterToDelete)
        }
    }

    // KMK -->
    /**
     * Deletes duplicate chapters when `removeAfterReadSlots` = "Last read chapter" (0).
     *
     * Ignore the case where `removeAfterReadSlots` > 0 while `skipDupe` = true as we don't know
     * where the chapters to be deleted are in the filtered [chapterList].
     *
     * For the case where `skipDupe` = false, chapters at should be deleted normally by [deleteChapterIfNeeded]
     * based on the `removeAfterReadSlots` offset while the user is reading sequentially.
     */
    private fun deleteDupChapterIfNeeded(chapterToDelete: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots().get()
        if (removeAfterReadSlots != 0) return
        enqueueDeleteReadChapters(chapterToDelete)
    }
    // KMK <--

    /**
     * Saves the chapter progress (last read page and whether it's read)
     * if incognito mode isn't on.
     */
    private suspend fun updateChapterProgress(
        readerChapter: ReaderChapter,
        page: Page,
        // SY -->
        hasExtraPage: Boolean,
        // SY <--
    ) {
        val pageIndex = page.index
        if (!incognitoMode && page.status !is Page.State.Error) {
            readerChapter.chapter.last_page_read = pageIndex

            val completed = readerChapter.pages?.lastIndex == pageIndex ||
                // SY -->
                (hasExtraPage && readerChapter.pages?.lastIndex?.minus(1) == page.index)
            // SY <--
            val progressManga = manga
            val bridgeStore = eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
            val expectedBridge = if (completed && progressManga != null) {
                bridgeStore.getLinkForBridge(progressManga.id)?.takeIf {
                    it.bridgeSourceId == progressManga.source && it.bridgeUrl == progressManga.url
                }
            } else {
                null
            }
            if (completed) {
                updateChapterProgressOnComplete(readerChapter)
            }

            updateChapter.await(
                ChapterUpdate(
                    id = readerChapter.chapter.id!!,
                    read = readerChapter.chapter.read,
                    lastPageRead = readerChapter.chapter.last_page_read.toLong(),
                ),
            )

            if (completed && readerChapter.chapter.read && progressManga != null && expectedBridge != null) {
                // A saved row alone does not establish which donor owned this reader session.
                try {
                    val saved = Injekt.get<tachiyomi.domain.chapter.interactor.GetChapter>()
                        .awaitStrict(readerChapter.chapter.id!!)
                    val liveDonor = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>().awaitStrict(progressManga.id)
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (saved != null && saved.read && saved.mangaId == progressManga.id &&
                        saved.url == readerChapter.chapter.url && saved.name == readerChapter.chapter.name &&
                        liveDonor != null && liveDonor.source == progressManga.source && liveDonor.url == progressManga.url
                    ) {
                        bridgeStore.onBridgeChapterRead(saved, expectedBridge)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The chapter update has already been submitted. Do not infer bridge
                    // progress from an unverified row or crash the reader on a readback error.
                    android.util.Log.w("ReaderViewModel", "Bridge read verification failed")
                }
            }

            // SY -->
            // KMK -->
            // Enqueue only after the chapter progress write has returned; coalesce
            // simultaneous read/open triggers. The legacy updater can report errors
            // internally, so this is not proof of successful durable persistence.
            if ((completed || pageIndex == 0) && syncPreferences.isSyncEnabled()) {
                val triggers = syncPreferences.getSyncTriggerOptions()
                if ((completed && triggers.syncOnChapterRead) || (pageIndex == 0 && triggers.syncOnChapterOpen)) {
                    SyncDataJob.startNow(Injekt.get<Application>())
                }
            }
            // KMK <--
            // SY <--
        }
    }

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        readerChapter.chapter.read = true
        // TakimiSU v2.1 --> Track bridge progress & scanlator pin
        val mId = manga?.id ?: -1L
        if (mId > 0L) {
            if (Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
                    .getBoolean(eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.AUTO_PIN_ENABLED_PREF_KEY, true)
                    .get()
            ) {
                eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.recordLastReadScanlator(mId, readerChapter.chapter.scanlator)
            }
        }
        // TakimiSU v2.1 <--
        // SY -->
        if (manga?.isEhBasedManga() == true) {
            viewModelScope.launchNonCancellable {
                val chapterUpdates = unfilteredChapterList
                    .filter { it.sourceOrder > readerChapter.chapter.source_order }
                    .map { chapter ->
                        ChapterUpdate(id = chapter.id, read = true)
                    }
                updateChapter.awaitAll(chapterUpdates)
            }
        }
        // SY <--

        updateTrackChapterRead(readerChapter)
        deleteChapterIfNeeded(readerChapter)

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        val hasScanlatorPinDedupe = manga?.id?.let {
            eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.getPin(it) != null
        } == true && Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
            .getBoolean(eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.SKIP_DUPE_BY_PIN_PREF_KEY, true)
            .get()
        if (!markDuplicateAsRead && !hasScanlatorPinDedupe) return

        val completedChapter = readerChapter.chapter.toDomainChapter() ?: return
        val sameManga = unfilteredChapterList.filter { it.mangaId == completedChapter.mangaId }
        val variants = tachiyomi.domain.chapter.service.ChapterVariants.group(sameManga)
            .firstOrNull { group -> group.key != null && group.versions.any { it.id == completedChapter.id } }
            ?.versions.orEmpty()
        val duplicateUnreadChapters = variants
            .mapNotNull { chapter ->
                if (
                    !chapter.read && chapter.id != completedChapter.id
                ) {
                    ChapterUpdate(id = chapter.id, read = true)
                        // KMK -->
                        .also { deleteDupChapterIfNeeded(ReaderChapter(chapter.copy(read = true))) }
                    // KMK <--
                } else {
                    null
                }
            }
        updateChapter.awaitAll(duplicateUnreadChapters)
    }

    fun restartReadTimer() {
        readerResumed = true
        startReadTimerIfResumed()
    }

    private fun startReadTimerIfResumed() {
        if (!readerResumed) return
        val chapterId = getCurrentChapter()?.chapter?.id ?: return
        if (incognitoMode) return
        chapterReadStartTime.compareAndSet(null, ReadTimer(chapterId, SystemClock.elapsedRealtime()))
    }

    private fun takeReadSession(): HistoryUpdate? {
        val timer = chapterReadStartTime.getAndSet(null) ?: return null
        val duration = (SystemClock.elapsedRealtime() - timer.startedAt).coerceAtLeast(0L)
        if (duration == 0L || incognitoMode) return null
        return HistoryUpdate(timer.chapterId, Date(), duration, java.util.UUID.randomUUID().toString())
    }

    fun pauseReadTimer(): HistoryUpdate? {
        readerResumed = false
        return takeReadSession()
    }

    suspend fun saveReadSession(session: HistoryUpdate) {
        try {
            upsertHistory.recordReadingSession(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Unable to save reading session" }
        }
    }

    suspend fun updateHistory() {
        takeReadSession()?.let { saveReadSession(it) }
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     */
    suspend fun loadNextChapter(): Boolean {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return false
        return loadAdjacent(nextChapter)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     */
    suspend fun loadPreviousChapter(): Boolean {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return false
        return loadAdjacent(prevChapter)
    }

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    fun getSource() = manga?.source?.let { sourceManager.getOrStub(it) } as? HttpSource

    fun getChapterUrl(): String? {
        val sChapter = getCurrentChapter()?.chapter ?: return null
        val source = if (manga?.source == MERGED_SOURCE_ID) {
            state.value.mergedManga?.get(sChapter.manga_id)?.source?.let { sourceId ->
                sourceManager.getOrStub(sourceId) as? HttpSource
            }
        } else {
            getSource()
        } ?: return null

        return try {
            source.getChapterUrl(sChapter)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    /**
     * Bookmarks the currently active chapter.
     */
    fun toggleChapterBookmark() {
        val chapter = getCurrentChapter()?.chapter ?: return
        val bookmarked = !chapter.bookmark
        chapter.bookmark = bookmarked

        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapter.id!!,
                    bookmark = bookmarked,
                ),
            )
        }

        mutableState.update {
            it.copy(
                bookmarked = bookmarked,
            )
        }
    }

    // SY -->
    fun toggleBookmark(chapterId: Long, bookmarked: Boolean) {
        val chapter = chapterList.find { it.chapter.id == chapterId }?.chapter ?: return
        chapter.bookmark = bookmarked
        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapterId,
                    bookmark = bookmarked,
                ),
            )
        }
    }
    // SY <--

    /**
     * Returns the viewer position used by this manga or the default one.
     */
    // KMK -->
    // Positive evidence lives only as long as this reader. It never becomes a viewer flag.
    private var stripTitleId: Long? = null

    internal fun canDetectPageShape(): Boolean {
        val title = manga ?: return false
        return ReadingMode.fromPreference(title.readingMode.toInt()) == ReadingMode.DEFAULT &&
            state.value.modeChoice.mode != ReadingMode.WEBTOON && readerPreferences.useAutoWebtoon().get()
    }

    internal fun acceptStripShape(): Boolean {
        if (!canDetectPageShape()) return false
        stripTitleId = manga?.id ?: return false
        return true
    }

    internal fun resolveReadingMode(): ReaderModeChoice {
        val title = manga
        return resolveReaderMode(
            stored = ReadingMode.fromPreference(title?.readingMode?.toInt()),
            default = ReadingMode.fromPreference(readerPreferences.defaultReadingMode().get()),
            autoWebtoon = title != null && readerPreferences.useAutoWebtoon().get(),
        ) {
            if (checkNotNull(title).id == stripTitleId) {
                exh.util.MangaType.TYPE_WEBTOON
            } else {
                title.mangaType(sourceName = state.value.readerSourceName)
            }
        }
    }
    // KMK <--

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        val manga = manga ?: return
        runBlocking(Dispatchers.IO) {
            setMangaViewerFlags.awaitSetReadingMode(manga.id, readingMode.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultOrientationType().get()
        val orientation = ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt())
        return when {
            resolveDefault && orientation == ReaderOrientation.DEFAULT -> default
            else -> manga?.readerOrientation?.toInt() ?: default
        }
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        val manga = manga ?: return
        viewModelScope.launchIO {
            setMangaViewerFlags.awaitSetOrientation(manga.id, orientation.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    // SY -->
    fun toggleCropBorders(): Boolean {
        // KMK -->
        val readingMode = state.value.modeChoice.mode.flagValue
        // KMK <--
        val isPagerType = ReadingMode.isPagerType(readingMode)
        val isWebtoon = ReadingMode.WEBTOON.flagValue == readingMode
        return if (isPagerType) {
            readerPreferences.cropBorders().toggle()
        } else if (isWebtoon) {
            readerPreferences.cropBordersWebtoon().toggle()
        } else {
            readerPreferences.cropBordersContinuousVertical().toggle()
        }
    }
    // SY <--

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    // SY -->
    fun showEhUtils(visible: Boolean) {
        mutableState.update { it.copy(ehUtilsVisible = visible) }
    }

    fun setIndexChapterToShift(index: Long?) {
        mutableState.update { it.copy(indexChapterToShift = index) }
    }

    fun setIndexPageToShift(index: Int?) {
        mutableState.update { it.copy(indexPageToShift = index) }
    }

    fun openChapterListDialog() {
        mutableState.update { it.copy(dialog = Dialog.ChapterList) }
    }

    fun setDoublePages(doublePages: Boolean) {
        mutableState.update { it.copy(doublePages = doublePages) }
    }

    fun openAutoScrollHelpDialog() {
        mutableState.update { it.copy(dialog = Dialog.AutoScrollHelp) }
    }

    fun openBoostPageHelp() {
        mutableState.update { it.copy(dialog = Dialog.BoostPageHelp) }
    }

    fun openRetryAllHelp() {
        mutableState.update { it.copy(dialog = Dialog.RetryAllHelp) }
    }

    fun toggleAutoScroll(enabled: Boolean) {
        // KMK -->
        if (enabled && !state.value.isAutoScrollEnabled) return
        if (enabled) TakimiReaderSession.stopAutoScroll()
        mutableState.update { it.copy(autoScroll = enabled) }
        // KMK <--
    }

    fun setAutoScrollFrequency(frequency: String) {
        mutableState.update { it.copy(ehAutoscrollFreq = frequency) }
    }
    // SY <--

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openReadingModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.ReadingModeSelect) }
    }

    fun openOrientationModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.OrientationModeSelect) }
    }

    fun openPageDialog(page: ReaderPage/* SY --> */, extraPage: ReaderPage? = null/* SY <-- */) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page, extraPage)) }
    }

    fun openSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.Settings) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage(useExtraPage: Boolean) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga().get()) {
            DiskUtil.buildValidFilename(manga.title)
        } else {
            ""
        }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    // SY -->
    fun saveImages() {
        val (firstPage, secondPage) = (state.value.dialog as? Dialog.PageActions ?: return)
        val viewer = state.value.viewer as? PagerViewer ?: return
        val isLTR = (viewer !is R2LPagerViewer) xor (viewer.config.invertDoublePages)
        val bg = viewer.config.pageCanvasColor

        if (firstPage.status != Page.State.Ready) return
        if (secondPage?.status != Page.State.Ready) return

        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        // KMK -->
        val folder = if (readerPreferences.folderPerManga().get()) DiskUtil.buildValidFilename(manga.title) else ""
        viewModelScope.launchNonCancellable {
            try {
                val uri = saveImages(
                    page1 = firstPage,
                    page2 = secondPage,
                    isLTR = isLTR,
                    bg = bg,
                    location = Location.Pictures.create(folder),
                    manga = manga,
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    private fun saveImages(
        page1: ReaderPage,
        page2: ReaderPage,
        isLTR: Boolean,
        @ColorInt bg: Int,
        location: Location,
        manga: Manga,
    ): Uri {
        val stream1 = checkNotNull(page1.stream)
        val stream2 = checkNotNull(page2.stream)
        val first = checkNotNull(ImageUtil.decodeSpreadPage(stream1)) { "Cannot decode first page" }
        val merged = try {
            val second = checkNotNull(ImageUtil.decodeSpreadPage(stream2)) { "Cannot decode second page" }
            try {
                ImageUtil.mergeBitmaps(first, second, isLTR, 0, bg)
            } finally {
                second.recycle()
            }
        } finally {
            first.recycle()
        }
        val chapter = page1.chapter.chapter

        // ImageSaver adds the detected extension once.
        val filenameSuffix = " - ${page1.number}-${page2.number}"
        val filename = DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            MAX_FILE_NAME_BYTES - filenameSuffix.byteSize() - ".jpg".byteSize(),
        ) + filenameSuffix

        return merged.use { data ->
            imageSaver.save(
                image = Image.Page(
                    inputStream = { data.inputStream() },
                    name = filename,
                    location = location,
                ),
            )
        }
        // KMK <--
    }
    // SY <--

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(
        copyToClipboard: Boolean,
        // SY -->
        useExtraPage: Boolean,
        // SY <--
    ) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    // SY -->
    fun shareImages(copyToClipboard: Boolean) {
        val (firstPage, secondPage) = (state.value.dialog as? Dialog.PageActions ?: return)
        val viewer = state.value.viewer as? PagerViewer ?: return
        val isLTR = (viewer !is R2LPagerViewer) xor (viewer.config.invertDoublePages)
        val bg = viewer.config.pageCanvasColor

        if (firstPage.status != Page.State.Ready) return
        if (secondPage?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = saveImages(
                    page1 = firstPage,
                    page2 = secondPage,
                    isLTR = isLTR,
                    bg = bg,
                    location = Location.Cache,
                    manga = manga,
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, firstPage, secondPage))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }
    // SY <--

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover(useExtraPage: Boolean) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                manga.editCover(Injekt.get(), stream())
                if (manga.isLocal() || manga.favorite) {
                    SetAsCoverResult.Success
                } else {
                    SetAsCoverResult.AddToLibraryFirst
                }
            } catch (_: Exception) {
                SetAsCoverResult.Error
            }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterRead(readerChapter: ReaderChapter) {
        if (incognitoMode) return
        if (!trackPreferences.autoUpdateTrack().get()) return

        val manga = manga ?: return
        val context = Injekt.get<Application>()

        viewModelScope.launchNonCancellable {
            trackChapter.await(context, manga.id, readerChapter.chapter.chapter_number.toDouble())
        }
    }

    /**
     * Enqueues this [chapter] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting it across process deaths.
     */
    private fun enqueueDeleteReadChapters(chapter: ReaderChapter) {
        if (!chapter.chapter.read) return
        val mergedManga = state.value.mergedManga
        // SY -->
        val manga = if (mergedManga.isNullOrEmpty()) {
            manga
        } else {
            mergedManga[chapter.chapter.manga_id]
        } ?: return
        // SY <--

        viewModelScope.launchNonCancellable {
            downloadManager.enqueueChaptersToDelete(listOf(chapter.chapter.toDomainChapter()!!), manga)
        }
    }

    /**
     * Deletes all the pending chapters. This operation will run in a background thread and errors
     * are ignored.
     */
    private fun deletePendingChapters() {
        viewModelScope.launchNonCancellable {
            downloadManager.deletePendingChapters()
        }
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        val viewerChapters: ViewerChapters? = null,
        val bookmarked: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val currentPage: Int = -1,

        /**
         * Viewer used to display the pages (pager, webtoon, ...).
         */
        val viewer: Viewer? = null,
        // KMK -->
        val modeChoice: ReaderModeChoice = ReaderModeChoice(ReadingMode.DEFAULT),
        val readerSourceName: String? = null,
        // KMK <--
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        @field:IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,

        // SY -->
        /** for display page number in double-page mode */
        val currentPageText: String = "",
        val meta: RaisedSearchMetadata? = null,
        val mergedManga: Map<Long, Manga>? = null,
        val ehUtilsVisible: Boolean = false,
        val lastShiftDoubleState: Boolean? = null,
        val indexPageToShift: Int? = null,
        val indexChapterToShift: Long? = null,
        val doublePages: Boolean = false,
        val dateRelativeTime: Boolean = true,
        val autoScroll: Boolean = false,
        val isAutoScrollEnabled: Boolean = false,
        val ehAutoscrollFreq: String = "",
        // SY <--
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object Settings : Dialog
        data object ReadingModeSelect : Dialog
        data object OrientationModeSelect : Dialog

        // SY -->
        data object ChapterList : Dialog
        // SY <--

        data class PageActions(
            val page: ReaderPage,
            // SY -->
            val extraPage: ReaderPage? = null,
            // SY <--
        ) : Dialog

        // SY -->
        data object AutoScrollHelp : Dialog
        data object RetryAllHelp : Dialog
        data object BoostPageHelp : Dialog
        // SY <--
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object PageChanged : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(
            val uri: Uri,
            val page: ReaderPage,
            // SY -->
            val secondPage: ReaderPage? = null,
            // SY <--
        ) : Event
        data class CopyImage(val uri: Uri) : Event
    }
}
