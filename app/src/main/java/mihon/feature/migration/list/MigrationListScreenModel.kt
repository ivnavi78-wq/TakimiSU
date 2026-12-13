package mihon.feature.migration.list

import android.app.Application
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import exh.source.MERGED_SOURCE_ID
import exh.util.ThrottleManager
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.ChapterProgressConflict
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.StaleChapterReview
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import mihon.feature.migration.list.search.firstVerifiedInOrder
import mihon.feature.migration.list.search.migrationRequest
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.workTitles
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrationListScreenModel(
    mangaIds: Collection<Long>,
    extraSearchQuery: String?,
    // KMK -->
    runManually: Boolean = false,
    // KMK <--
    val preferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val migrateManga: MigrateMangaUseCase = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
) : StateScreenModel<MigrationListScreenModel.State>(State()) {

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery, strictSelection = true)

    // SY -->
    private val throttleManager = ThrottleManager()
    // SY <--

    val items
        inline get() = state.value.items

    private var hideUnmatched = preferences.migrationHideUnmatched().get()
    private var hideWithoutUpdates = preferences.migrationHideWithoutUpdates().get()
    // KMK -->
    private var prioritizeByChapters = preferences.migrationPrioritizeByChapters().get()
    private var deepSearchMode = preferences.migrationDeepSearchMode().get()
    // KMK <--

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    init {
        screenModelScope.launchIO {
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            source = sourceManager.resolveSource(manga.source).getNameForMangaInfo(
                                // KMK -->
                                if (manga.source == MERGED_SOURCE_ID) {
                                    sourceManager.getMergedSources(manga.id)
                                } else {
                                    null
                                },
                                // KMK <--
                            ).let { label ->
                                if (label == manga.source.toString()) {
                                    Injekt.get<Application>().stringResource(KMR.strings.transfer_missing_source)
                                } else {
                                    label
                                }
                            },
                            parentContext = screenModelScope.coroutineContext,
                            // KMK -->
                        ).apply {
                            if (runManually) searchResult.value = SearchResult.NotFound
                            // KMK <--
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
            mutableState.update { it.copy(items = manga.toImmutableList()) }
            // KMK -->
            if (runManually) return@launchIO
            // KMK <--
            runMigrations(manga)
        }
    }

    private suspend fun getChapterInfo(id: Long) = getChaptersByMangaId.await(id).let { chapters ->
        ChapterInfo(
            latestChapter = chapters.maxOfOrNull { it.chapterNumber },
            chapterCount = chapters.size,
        )
    }

    // KMK -->
    private suspend fun Manga.toSuccessSearchResult(info: ChapterInfo? = null): SearchResult.Success {
        val chapterInfo = info ?: getChapterInfo(id)
        // KMK <--
        val source = sourceManager.getOrStub(source).getNameForMangaInfo()
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        // SY -->
        throttleManager.resetThrottle()
        // SY <--
        // KMK -->
        val sources = preferences.migrationSources().get().distinct().mapNotNull { sourceManager.get(it) }
        // KMK <--

        for (manga in mangas) {
            if (!currentCoroutineContext().isActive) break
            if (manga.manga.id !in state.value.mangaIds) continue
            if (manga.searchResult.value != SearchResult.Searching) continue
            if (!manga.migrationScope.isActive) continue

            // KMK -->
            val job = manga.migrationScope.async {
                TakimiTimings.measure(TakimiTimings.Metric.MIGRATION_SEARCH, sources.size) {
                    val original = manga.manga
                    val titles = original.workTitles()
                    val custom = eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore.getRadarQuery(original.id)
                    val queries = (titles + custom).filter { it.isNotBlank() }.distinct()
                    val deep = deepSearchMode
                    if (prioritizeByChapters) {
                        val sourceSemaphore = Semaphore(5)
                        sources.map { source ->
                            async {
                                sourceSemaphore.withPermit {
                                    val hit = discover(original, source, deep, queries) ?: return@withPermit null
                                    verify(original, source, hit, titles)
                                }
                            }
                        }.awaitAll().filterNotNull().maxByOrNull { it.second.latestChapter ?: 0.0 }
                    } else {
                        firstVerifiedInOrder(
                            sources,
                            discover = { discover(original, it, deep, queries) },
                            verify = { source, hit -> verify(original, source, hit, titles) },
                        )
                    }
                }
            }
            manga.searchingJob = job
            val result = try {
                job.await()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                continue
            }

            val display = result?.first?.toSuccessSearchResult(result.second) ?: SearchResult.NotFound
            if (manga.searchingJob !== job || !manga.searchResult.compareAndSet(SearchResult.Searching, display)) continue
            // KMK <--

            if (result == null && hideUnmatched) {
                removeManga(manga, skipped = true)
            }
            if (result != null &&
                hideWithoutUpdates &&
                (result.second.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
            ) {
                removeManga(manga, skipped = true)
            }

            updateMigrationProgress()
        }
    }

    // KMK -->
    private suspend fun discover(
        manga: Manga,
        source: Source,
        deep: Boolean,
        queries: List<String>,
    ): Manga? {
        if (SourceRateLimiter.remainingCooldownMillis(source.id) > 0L) return null
        return try {
            withTimeoutOrNull(15_000L) {
                val result = if (deep) {
                    smartSearchEngine.deepSearch(source, manga.title, queries)
                } else {
                    smartSearchEngine.regularSearch(source, manga.title, queries)
                }
                result?.takeIf { it.url.isNotBlank() && (it.url != manga.url || source.id != manga.source) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun verify(
        manga: Manga,
        source: Source,
        searchResult: Manga,
        referenceTitles: List<String>,
    ): Pair<Manga, ChapterInfo>? {
        if (sourceManager.get(source.id) !== source || SourceRateLimiter.remainingCooldownMillis(source.id) > 0L) return null
        return try {
            val engine = tachiyomi.core.common.util.TakimiTitleEngine
            // KMK <--
            val localManga = networkToLocalManga(searchResult)
            val updated = migrationRequest(source.id) {
                updateMangaFromRemote(
                    manga = localManga,
                    fetchDetails = true,
                    fetchChapters = true,
                    throttleFunc = throttleManager::throttle,
                ).getOrThrow().manga
            }
            // KMK -->
            if (updated.source != source.id || updated.url != searchResult.url || sourceManager.get(source.id) !== source) return null
            // KMK <--
            val evidence = engine.identityEvidence(
                referenceTitles,
                updated.workTitles(),
                manga.author,
                updated.author,
                manga.artist,
                updated.artist,
            )
            fun editionTags(title: String) = engine.editionTags(title)
            if (!evidence.confirmed ||
                editionTags(manga.ogTitle.ifBlank { manga.title }) != editionTags(updated.ogTitle.ifBlank { updated.title })
            ) {
                return null
            }
            val info = getChapterInfo(updated.id)
            if (info.chapterCount == 0) return null
            updated to info
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun updateMigrationProgress() {
        mutableState.update { state ->
            state.copy(
                // KMK -->
                finishedCount = state.items.count { it.searchResult.value != SearchResult.Searching },
                migrationComplete = state.migrationComplete(),
                // KMK <--
            )
        }
        if (items.isEmpty() && state.value.dialog !is Dialog.Progress) {
            navigateBack()
        }
    }

    // KMK -->
    private fun State.migrationComplete() =
        // KMK <--
        items.all { it.searchResult.value != SearchResult.Searching } &&
            items.any { it.searchResult.value is SearchResult.Success }

    /** Set a manga picked from manual search to be used as migration target */
    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        val migratingManga = items.find { it.manga.id == current } ?: return
        // KMK -->
        migratingManga.searchingJob?.cancel()
        migratingManga.searchingJob = null
        // KMK <--
        migratingManga.searchResult.value = SearchResult.Searching
        screenModelScope.launchIO {
            val result = migratingManga.migrationScope.async {
                val manga = getManga.await(target) ?: return@async null
                try {
                    val source = sourceManager.get(manga.source)!!
                    migrationRequest(source.id) {
                        updateMangaFromRemote(
                            source = source,
                            manga = manga,
                            fetchChapters = true,
                            throttleFunc = throttleManager::throttle,
                        ).getOrThrow().manga
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
                .await()

            if (result == null) {
                migratingManga.searchResult.value = SearchResult.NotFound
                // KMK -->
                updateMigrationProgress()
                // KMK <--
                withUIContext { onMissingChapters() }
                return@launchIO
            }

            migratingManga.searchResult.value = result.toSuccessSearchResult()
            updateMigrationProgress()
        }
    }

    // KMK -->
    internal suspend fun previewMove(current: Manga, target: Manga, byNumber: Boolean): ChapterMoveReview? = withIOContext {
        try {
            migrateManga.previewMove(current, target, byNumber)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun confirmMigration(
        dialog: Dialog.Migrate,
        removeDownloads: Boolean,
        approvals: Map<Long, ChapterMoveReview>? = null,
    ) {
        val initial = state.value
        if (initial.dialog !== dialog || (dialog.copy && approvals != null)) return
        val matches = if (approvals == null) dialog.matches else dialog.matches.filter { it.first.manga.id in approvals }
        val first = matches.firstOrNull() ?: return
        // KMK <--
        val progress = Dialog.Progress(
            total = matches.size,
            copying = dialog.copy,
            currentTitle = first.first.manga.title,
            route = "${first.first.source} → ${first.second.source}",
        )
        if (!mutableState.compareAndSet(initial, initial.copy(dialog = progress, completedTargetId = null))) return
        val flags = preferences.migrationFlags().get() - MigrationFlag.REMOVE_DOWNLOAD
        val confirmedFlags = if (!dialog.copy && removeDownloads) flags + MigrationFlag.REMOVE_DOWNLOAD else flags
        screenModelScope.launchIO {
            for ((index, pair) in matches.withIndex()) {
                ensureActive()
                val (item, match) = pair
                // KMK -->
                var conflict: ChapterProgressConflict? = null
                var stale = false
                val succeeded = try {
                    if (approvals != null) {
                        migrateManga.moveByNumber(
                            item.manga,
                            match.manga,
                            confirmedFlags,
                            approvals.getValue(item.manga.id),
                            throttleFunc = throttleManager::throttle,
                        )
                    } else {
                        migrateManga(
                            current = item.manga,
                            target = match.manga,
                            replace = !dialog.copy,
                            presetFlags = confirmedFlags,
                            throttleFunc = throttleManager::throttle,
                        )
                    }
                    if (matches.size == 1) {
                        val target = match.manga
                        val current = getManga.await(target.id)
                        val verifiedId = current?.takeIf {
                            it.favorite && it.source == target.source && it.url == target.url
                        }?.id
                        mutableState.update { it.copy(completedTargetId = verifiedId) }
                    }
                    // KMK <--
                    removeManga(item)
                    item.migrationScope.cancel()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ChapterProgressConflict) {
                    // KMK -->
                    conflict = e
                    false
                } catch (_: StaleChapterReview) {
                    stale = true
                    false
                    // KMK <--
                } catch (e: Exception) {
                    logcat(LogPriority.WARN) { "Migration failed: ${e.javaClass.simpleName}" }
                    false
                }
                val next = matches.getOrNull(index + 1)
                mutableState.update { state ->
                    val active = state.dialog as? Dialog.Progress ?: return@update state
                    val finished = next == null || active.stopRequested
                    val updated = active.copy(
                        // KMK -->
                        results = active.results.add(
                            TransferResult(item.manga.id, item.manga.title, succeeded, conflict?.chapters ?: 0, conflict?.partial ?: 0, stale),
                        ),
                        // KMK <--
                        failures = active.failures + if (succeeded) 0 else 1,
                        currentTitle = if (finished) null else next?.first?.manga?.title,
                        route = if (!finished && next != null) "${next.first.source} → ${next.second.source}" else "",
                    )
                    state.copy(
                        dialog = updated,
                        finishedCount = if (finished) state.items.count { it.searchResult.value != SearchResult.Searching } else state.finishedCount,
                        migrationComplete = if (finished) state.migrationComplete() else state.migrationComplete,
                    )
                }
                if ((state.value.dialog as? Dialog.Progress)?.currentTitle == null) break
            }
        }
    }

    fun stopAfterTitle() {
        mutableState.update { state ->
            val progress = state.dialog as? Dialog.Progress ?: return@update state
            state.copy(dialog = progress.copy(stopRequested = true))
        }
    }

    // KMK -->
    /** Reopen confirmation only for failed owners. Successful and unprocessed rows stay out. */
    fun retryFailures() = reopenFailures(copyConflicts = false)

    fun copyConflicts() = reopenFailures(copyConflicts = true)

    fun reviewNumberConflicts() = reopenFailures(copyConflicts = false, numbered = true)

    private fun reopenFailures(copyConflicts: Boolean, numbered: Boolean = false) {
        mutableState.update { current ->
            val result = current.dialog as? Dialog.Progress ?: return@update current
            val ids = if (copyConflicts || numbered) result.conflictIds() else result.retryIds()
            if (ids.isEmpty()) return@update current
            val retry = current.items.mapNotNull { item ->
                if (item.manga.id !in ids) return@mapNotNull null
                (item.searchResult.value as? SearchResult.Success)?.let { item to it }
            }
            current.copy(
                dialog = if (retry.isEmpty()) {
                    null
                } else {
                    Dialog.Migrate(
                        copy = copyConflicts || result.copying,
                        matches = retry,
                        skippedCount = ids.size - retry.size,
                        removeDownloads = false,
                        numbered = numbered,
                        includesChapters = MigrationFlag.CHAPTER in preferences.migrationFlags().get(),
                    )
                },
                completedTargetId = null,
            )
        }
    }
    // KMK <--

    fun closeTransferResult() {
        val current = state.value
        val progress = current.dialog as? Dialog.Progress ?: return
        if (progress.currentTitle != null) return
        if (mutableState.compareAndSet(current, current.copy(dialog = null)) && current.items.isEmpty()) {
            screenModelScope.launchIO { navigateBack() }
        }
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    // KMK -->
    /** Cancel searching without remove it from list so user can perform manual search */
    fun cancelManga(mangaId: Long) {
        screenModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            item.searchingJob?.cancel()
            item.searchingJob = null
            item.searchResult.value = SearchResult.NotFound
            updateMigrationProgress()
        }
    }
    // KMK <--

    fun removeManga(mangaId: Long) {
        screenModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            removeManga(item, skipped = true)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga, skipped: Boolean = false) {
        mutableState.update {
            if (item !in it.items) return@update it
            it.copy(
                items = it.items.toPersistentList().remove(item),
                skippedCount = it.skippedCount + if (skipped) 1 else 0,
            )
        }
    }

    override fun onDispose() {
        super.onDispose()
        items.forEach {
            it.migrationScope.cancel()
        }
    }

    fun showMigrateDialog(copy: Boolean, mangaId: Long? = null) {
        mutableState.update { state ->
            if (state.dialog != null || (mangaId == null && !state.migrationComplete())) return@update state
            val candidates = if (mangaId == null) state.items else state.items.filter { it.manga.id == mangaId }
            val matches = candidates.mapNotNull { item ->
                (item.searchResult.value as? SearchResult.Success)?.let { item to it }
            }
            if (matches.isEmpty()) return@update state
            state.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    matches = matches,
                    skippedCount = if (mangaId == null) state.skippedCount + candidates.size - matches.size else 0,
                    removeDownloads = !copy && MigrationFlag.REMOVE_DOWNLOAD in preferences.migrationFlags().get(),
                    // KMK -->
                    includesChapters = MigrationFlag.CHAPTER in preferences.migrationFlags().get(),
                    // KMK <--
                ),
            )
        }
    }

    fun showExitDialog() {
        mutableState.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    // KMK -->
    fun openOptionsDialog() {
        mutableState.update {
            it.copy(dialog = Dialog.Options)
        }
    }

    fun updateOptions() {
        hideUnmatched = preferences.migrationHideUnmatched().get()
        hideWithoutUpdates = preferences.migrationHideWithoutUpdates().get()
        prioritizeByChapters = preferences.migrationPrioritizeByChapters().get()
        deepSearchMode = preferences.migrationDeepSearchMode().get()
    }
    // KMK <--

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
    )

    // KMK -->
    data class TransferResult(
        val mangaId: Long,
        val title: String,
        val succeeded: Boolean,
        val conflicts: Int = 0,
        val unfinished: Int = 0,
        val stale: Boolean = false,
    )
    // KMK <--

    sealed interface Dialog {
        data class Migrate(
            val copy: Boolean,
            val matches: List<Pair<MigratingManga, SearchResult.Success>>,
            val skippedCount: Int,
            val removeDownloads: Boolean,
            // KMK -->
            val numbered: Boolean = false,
            val includesChapters: Boolean = true,
            // KMK <--
        ) : Dialog
        data class Progress(
            val total: Int,
            val copying: Boolean,
            val currentTitle: String?,
            val route: String,
            val results: PersistentList<TransferResult> = persistentListOf(),
            val failures: Int = 0,
            val stopRequested: Boolean = false,
        ) : Dialog {
            // KMK -->
            fun conflictIds(): Set<Long> = if (copying || currentTitle != null) {
                emptySet()
            } else {
                results.filter { !it.succeeded && it.conflicts > 0 }.mapTo(mutableSetOf()) { it.mangaId }
            }
            // KMK <--

            fun retryIds(): Set<Long> = if (currentTitle != null) {
                emptySet()
            } else {
                results.filterNot { it.succeeded }.mapTo(mutableSetOf()) { it.mangaId }
            }
        }
        data object Exit : Dialog

        // KMK -->
        data object Options : Dialog
        // KMK <--
    }

    data class State(
        val items: ImmutableList<MigratingManga> = persistentListOf(),
        val finishedCount: Int = 0,
        val skippedCount: Int = 0,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
        val completedTargetId: Long? = null,
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }
}
