package mihon.domain.source.interactor

import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.ChapterBranchRefresh
import eu.kanade.tachiyomi.data.library.LibraryFetchBudget
import eu.kanade.tachiyomi.data.library.LibraryFetchDeadline
import eu.kanade.tachiyomi.data.library.LibrarySourcePhaseTimings
import eu.kanade.tachiyomi.data.library.LibrarySourcePhaseTimings.Phase
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.data.library.measurePhase
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.MangaUpdateAccess
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.CatalogueUpdatePlan
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.source.online.all.MergedSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal
import java.time.Instant

class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
) {
    /**
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     *
     * KMK -->
     * If [fetchChapters] is `false` and the manga has no chapters, chapters aren't synced: nothing is thrown, no new
     * chapters are returned, and the fetchInterval isn't updated even with [manualFetch].
     * KMK <--
     */
    suspend operator fun invoke(
        manga: Manga,
        fetchDetails: Boolean = false,
        fetchChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            fetchDetails = fetchDetails,
            fetchChapters = fetchChapters,
            manualFetch = manualFetch,
            // KMK -->
            fetchWindow = fetchWindow,
            // KMK <--
            // SY -->
            throttleFunc = throttleFunc,
            // SY <--
        )
    }

    /**
     * @param source Manually specify a source instead of getting it from `manga.source`.
     *
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     *
     * KMK -->
     * If [fetchChapters] is `false` and the manga has no chapters, chapters aren't synced: nothing is thrown, no new
     * chapters are returned, and the fetchInterval isn't updated even with [manualFetch].
     * KMK <--
     */
    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        fetchDetails: Boolean = false,
        fetchChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> = updateWithSource(
        source,
        manga,
        fetchDetails,
        fetchChapters,
        manualFetch,
        fetchWindow,
        throttleFunc,
    )

    // KMK -->
    internal suspend fun refreshMergedLibraryDetails(source: MergedSource, manga: Manga) {
        val details = fetchRemote(source, manga, emptyList(), fetchDetails = true, fetchChapters = false, throttleFunc = {}).manga
        check(awaitUpdateFromSource(manga, details, manualFetch = false)) { "Merged metadata was not saved" }
    }

    /** The bulk cover action must never reconcile chapters or move a title's download directory. */
    internal suspend fun refreshLibraryCover(source: Source, manga: Manga) = withIOContext {
        val details = if (source is LocalSource) {
            source.getMangaDetails(manga.toSManga(), scanChapterArchives = false)
        } else {
            fetchRemote(source, manga, emptyList(), fetchDetails = true, fetchChapters = false, throttleFunc = {}).manga
        }
        currentCoroutineContext().ensureActive()
        check(awaitUpdateFromSource(manga, details, manualFetch = true, allowTitleChange = false)) {
            "Library cover metadata was not saved"
        }
    }
    // KMK <--

    // KMK --> Bound the second fetch after Radar finds a donor. Never time out local chapter writes.
    internal suspend fun probeDonorChapters(
        source: Source,
        manga: Manga,
        onSourceFailure: (Exception) -> Unit = {},
        budget: LibraryFetchBudget = LibraryFetchBudget(totalMillis = 60_000L, idleMillis = 20_000L),
    ): Result<RemoteMangaUpdate> = updateWithSource(
        source,
        manga,
        false,
        true,
        true,
        Pair(0, 0),
        {},
        onSourceFailure,
        donorBudget = budget,
    )
    // KMK <--

    // KMK --> A removed, reassigned or newly excluded title is skipped without reporting a broken source.
    internal class StaleLibraryEntry : Exception()
    // KMK <--

    /** Library timeouts cover remote fetching, not local chapter/database writes. */
    internal suspend fun refreshLibraryChapters(
        source: Source,
        manga: Manga,
        fetchDetails: Boolean,
        fetchWindow: Pair<Long, Long>,
        budget: LibraryFetchBudget,
        onSourceFailure: (Exception) -> Unit,
        onSourceSuccess: () -> Unit = {},
        phaseTimings: LibrarySourcePhaseTimings? = null,
        automatic: Boolean = false,
    ): Result<RemoteMangaUpdate> = updateWithSource(
        source, manga, fetchDetails, true, false, fetchWindow, {}, onSourceFailure, budget, onSourceSuccess, phaseTimings,
        libraryRefresh = true, automatic = automatic,
    )

    private suspend fun updateWithSource(
        source: Source,
        manga: Manga,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
        manualFetch: Boolean,
        fetchWindow: Pair<Long, Long>,
        throttleFunc: suspend () -> Unit,
        onSourceFailure: ((Exception) -> Unit)? = null,
        budget: LibraryFetchBudget? = null,
        onSourceSuccess: (() -> Unit)? = null,
        phaseTimings: LibrarySourcePhaseTimings? = null,
        libraryRefresh: Boolean = false,
        automatic: Boolean = false,
        // KMK -->
        donorBudget: LibraryFetchBudget? = null,
        // KMK <--
    ): Result<RemoteMangaUpdate> {
        return try {
            val chapters = phaseTimings.measurePhase(Phase.CHAPTER_SNAPSHOT) { readChapterSnapshot(manga.id) }
            val update = try {
                // KMK --> On legacy ReManga the details parser refreshes the translation branches.
                val remanga = source.javaClass.name == TakimiUpdateAccelerator.REMANGA_CLASS
                suspend fun plannedFetch(requestDetails: Boolean = fetchDetails): SMangaUpdate {
                    suspend fun fetch() = fetchRemoteUnlocked(source, manga, chapters, requestDetails, fetchChapters, throttleFunc)
                    val detailsFirst = requestDetails && fetchChapters && remanga
                    if (!detailsFirst && phaseTimings == null) return fetch()
                    val plan = CatalogueUpdatePlan(detailsFirst, phaseTimings?.let { it::recordRemotePart })
                    return withContext(plan) { fetch() }
                }
                // KMK <--
                // KMK --> Library waits for the URL outside its deadline. Donor probes also bound that wait.
                val branch = if (fetchChapters && remanga) {
                    when (source.javaClass.superclass?.name) {
                        MangaUpdateAccess.KEI_SOURCE -> ChapterBranchRefresh(detailsRequested = fetchDetails)
                        HttpSource::class.java.name -> ChapterBranchRefresh(legacy = true, detailsRequested = fetchDetails)
                        else -> null
                    }
                } else {
                    null
                }
                suspend fun lockedFetch() = MangaUpdateAccess.run(source, manga.url) {
                    phaseTimings.measurePhase(Phase.REMOTE_FETCH) {
                        suspend fun fetchWithBranchCheck(priority: SourceRequestPriority): SMangaUpdate {
                            if (branch == null) return plannedFetch()
                            return branch.fetch(loadChapters = { plannedFetch() }) {
                                SourceRateLimiter.withPermitOrDefer(source.id, priority) {
                                    plannedFetch(requestDetails = true)
                                }
                            }
                        }
                        // Keep the donor watchdog and branch observer active across both ReManga requests.
                        if (donorBudget != null) return@measurePhase fetchWithBranchCheck(SourceRequestPriority.USER_ACTION)
                        if (budget == null) {
                            if (branch == null) return@measurePhase plannedFetch()
                            return@measurePhase LibraryCallCancellation.duringFetch(onNotFound = branch::observe) {
                                fetchWithBranchCheck(SourceRequestPriority.USER_ACTION)
                            }
                        }
                        val sample = phaseTimings?.fetchTimings?.Sample(budget.totalMillis)
                        var deadline = false
                        var successful = false
                        try {
                            budget.run(
                                onCancelling = sample?.let { it::cancelling },
                                onEvent = sample?.let { it::httpEvent },
                                onNotFound = { stage ->
                                    phaseTimings?.recordNotFound(stage)
                                    branch?.observe(stage)
                                },
                            ) {
                                fetchWithBranchCheck(SourceRequestPriority.BACKGROUND)
                            }.also { successful = true }
                        } catch (e: LibraryFetchDeadline) {
                            deadline = true
                            throw e
                        } finally {
                            sample?.finish(deadline, successful)
                        }
                    }
                }
                if (donorBudget != null) {
                    donorBudget.run(onNotFound = { branch?.observe(it) }) { lockedFetch() }
                } else {
                    lockedFetch()
                }
                // KMK <--
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                onSourceFailure?.invoke(e)
                throw e
            }
            currentCoroutineContext().ensureActive()
            onSourceSuccess?.invoke()
            Result.success(
                phaseTimings.measurePhase(Phase.LOCAL_APPLY) {
                    // KMK --> Refresh instructions may have changed during a slow network response.
                    val target = if (libraryRefresh) {
                        val current = mangaRepository.getMangaByIdOrNull(manga.id)
                        if (current == null || current.source != manga.source || current.url != manga.url ||
                            (manga.favorite && !current.favorite) ||
                            (automatic && manga.favorite && current.fetchInterval == -tachiyomi.domain.manga.interactor.FetchInterval.MANUAL_DISABLE)
                        ) {
                            throw StaleLibraryEntry()
                        }
                        current
                    } else {
                        manga
                    }
                    // KMK <--
                    applyRemote(
                        source,
                        target,
                        update,
                        fetchChapters,
                        manualFetch,
                        fetchWindow,
                        applyDetails = !libraryRefresh || fetchDetails,
                        requireSavedDetails = libraryRefresh && fetchDetails,
                    )
                },
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is StaleLibraryEntry) return Result.failure(e)
            if (onSourceFailure == null) {
                logcat(LogPriority.ERROR, e)
            } else {
                android.util.Log.w("UpdateMangaFromRemote", "Source refresh failed")
            }
            Result.failure(e)
        }
    }

    // KMK -->
    /** Prepared values are operation-local, not a persistent cache or an authorization to migrate. */
    internal class PreparedMigrationRefresh(
        val source: Source,
        val manga: Manga,
        val chapters: List<Chapter>,
        val update: SMangaUpdate,
    )

    private suspend fun readChapterSnapshot(mangaId: Long): List<Chapter> =
        chapterRepository.getChapterByMangaId(mangaId).sortedBy { it.sourceOrder }

    private suspend fun fetchRemote(
        source: Source,
        manga: Manga,
        chapters: List<Chapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
        throttleFunc: suspend () -> Unit,
    ): SMangaUpdate = MangaUpdateAccess.run(source, manga.url) {
        fetchRemoteUnlocked(source, manga, chapters, fetchDetails, fetchChapters, throttleFunc)
    }

    private suspend fun fetchRemoteUnlocked(
        source: Source,
        manga: Manga,
        chapters: List<Chapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
        throttleFunc: suspend () -> Unit,
    ): SMangaUpdate = withIOContext {
        val inputManga = manga.toSManga()
        val inputChapters = chapters.map(Chapter::toSChapter)
        if (source is EHentai) {
            source.getMangaUpdate(inputManga, inputChapters, fetchDetails, fetchChapters, throttleFunc)
        } else {
            val result = source.getMangaUpdate(inputManga, inputChapters, fetchDetails, fetchChapters)
            if (fetchDetails && MangaUpdateAccess.unavailableDetails(source.javaClass.name, result.manga.description)) {
                // The extension sometimes substitutes the login notice for the entire synopsis.
                // Keep usable chapters, but never save this as metadata or count a cover refresh.
                if (!fetchChapters || result.chapters.isEmpty()) throw IllegalStateException(result.manga.description)
                SMangaUpdate(manga.toSManga(), result.chapters)
            } else {
                result
            }
        }
    }

    /**
     * Separate fetching from host-side writes. Ordinary HTTP preparation may run
     * before the migration gate; special sources retain gated preparation.
     */
    internal suspend fun prepareMigrationRefresh(
        source: Source,
        manga: Manga,
        throttleFunc: suspend () -> Unit,
    ): PreparedMigrationRefresh {
        currentCoroutineContext().ensureActive()
        check(source.id == manga.source && sourceManager.get(manga.source) === source) {
            "Migration source changed"
        }
        check(mangaRepository.getMangaByIdOrNull(manga.id) == manga) { "Migration target changed before fetch" }
        val chapters = readChapterSnapshot(manga.id)
        val update = fetchRemote(source, manga, chapters, false, true, throttleFunc)
        currentCoroutineContext().ensureActive()
        return PreparedMigrationRefresh(source, manga, chapters, update)
    }

    /** Reject stale inputs before host-side effects; this is not a DB-wide compare-and-swap. */
    private suspend fun validateMigrationRefresh(prepared: PreparedMigrationRefresh) {
        currentCoroutineContext().ensureActive()
        val (source, manga) = prepared.source to prepared.manga
        check(sourceManager.get(manga.source) === source) { "Migration source changed during fetch" }
        check(mangaRepository.getMangaByIdOrNull(manga.id) == manga) { "Migration target changed during fetch" }
        check(readChapterSnapshot(manga.id) == prepared.chapters) { "Migration target chapters changed during fetch" }
        currentCoroutineContext().ensureActive()
    }

    internal suspend fun applyMigrationRefresh(prepared: PreparedMigrationRefresh): RemoteMangaUpdate {
        validateMigrationRefresh(prepared)
        return applyRemote(prepared.source, prepared.manga, prepared.update, true, false, Pair(0, 0), requireSavedDetails = true)
    }

    private suspend fun applyRemote(
        source: Source,
        manga: Manga,
        update: SMangaUpdate,
        fetchChapters: Boolean,
        manualFetch: Boolean,
        fetchWindow: Pair<Long, Long>,
        requireSavedDetails: Boolean = false,
        applyDetails: Boolean = true,
    ): RemoteMangaUpdate = withIOContext {
        val savedDetails = !applyDetails || awaitUpdateFromSource(manga, update.manga, manualFetch)
        check(!requireSavedDetails || savedDetails) { "Remote details were not saved" }
        val newChapters = if (source is MergedSource) {
            source.fetchChaptersAndSync(manga, downloadChapters = manualFetch)
        } else if (!fetchChapters && update.chapters.isEmpty()) {
            // No requested chapter fetch and no existing chapters: nothing to sync.
            emptyList()
        } else {
            syncChaptersWithSource.await(
                rawSourceChapters = update.chapters,
                manga = manga,
                source = source,
                manualFetch = manualFetch,
                fetchWindow = fetchWindow,
            )
        }
        RemoteMangaUpdate(mangaRepository.getMangaById(manga.id), newChapters)
    }
    // KMK <--

    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        manualFetch: Boolean,
        // KMK -->
        allowTitleChange: Boolean = true,
        // KMK <--
    ): Boolean {
        val remoteTitle = try {
            remoteManga.title
        } catch (_: UninitializedPropertyAccessException) {
            ""
        }

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (allowTitleChange && remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles().get())) {
                remoteTitle
            } else {
                null
            }

        // KMK --> Only invalidate the source image. The chosen URL may point at an independent custom cover.
        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }
        val refreshCover = thumbnailUrl != null && (manualFetch || localManga.ogThumbnailUrl != thumbnailUrl)
        val displaysSourceCover = localManga.thumbnailUrl == localManga.ogThumbnailUrl
        val coverLastModified = when {
            !refreshCover || !displaysSourceCover -> null
            localManga.isLocal() -> Instant.now().toEpochMilli()
            localManga.hasCustomCover(coverCache) -> null
            else -> Instant.now().toEpochMilli()
        }
        // KMK <--

        val update = MangaUpdate(
            id = localManga.id,
            title = title,
            coverLastModified = coverLastModified,
            author = remoteManga.author,
            artist = remoteManga.artist,
            description = remoteManga.description,
            genre = remoteManga.getGenres(),
            thumbnailUrl = thumbnailUrl,
            status = remoteManga.status.toLong(),
            updateStrategy = remoteManga.update_strategy,
            initialized = true,
            memo = remoteManga.memo,
        )
        // A remote snapshot with no new metadata does not need another SQL write.
        // Manual detail refresh keeps its existing explicit refresh behavior.
        if (!manualFetch && !hasRemoteMetadataChange(localManga, update)) return true

        val success = mangaRepository.update(update)
        // KMK --> On a failed write the old image is still the current one and must remain usable offline.
        if (success && refreshCover && displaysSourceCover && !localManga.isLocal()) {
            coverCache.deleteFromCache(localManga, false)
        }
        // KMK <--
        if (success && title != null && title != localManga.ogTitle) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }
}

/** Mirror nullable partial-update semantics and compare original, not user-overridden metadata. */
internal fun hasRemoteMetadataChange(manga: Manga, update: MangaUpdate): Boolean =
    (update.title != null && update.title != manga.ogTitle) ||
        (update.coverLastModified != null && update.coverLastModified != manga.coverLastModified) ||
        (update.author != null && update.author != manga.ogAuthor) ||
        (update.artist != null && update.artist != manga.ogArtist) ||
        (update.description != null && update.description != manga.ogDescription) ||
        (update.genre != null && update.genre != manga.ogGenre) ||
        (update.thumbnailUrl != null && update.thumbnailUrl != manga.ogThumbnailUrl) ||
        (update.status != null && update.status != manga.ogStatus) ||
        (update.updateStrategy != null && update.updateStrategy != manga.updateStrategy) ||
        (update.initialized != null && update.initialized != manga.initialized) ||
        (update.memo != null && update.memo != manga.memo)
