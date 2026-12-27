package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.service.ChapterCoverage
import tachiyomi.domain.chapter.service.ChapterMigrationPlan
import tachiyomi.domain.chapter.service.ChapterMovePlan
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant

// KMK -->
internal class StaleChapterReview : IllegalStateException()

internal class ChapterProgressConflict(
    val chapters: Int,
    val partial: Int,
    val reasonCounts: Map<String, Int>?,
    val numbered: ChapterMoveReview,
) :
    IllegalStateException("Не удалось безопасно перенести прогресс: $chapters глав, из них с незавершённой позицией — $partial. Оригинал сохранён.")
// KMK <--

class MigrateMangaUseCase(
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val insertTrack: InsertTrack,
    private val coverCache: CoverCache,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // KMK -->
    private val getHistory: GetHistory,
    private val upsertHistory: UpsertHistory,
    // KMK <--
) {
    companion object {
        internal val migrationLock = kotlinx.coroutines.sync.Mutex()

        // Global order: backup/sync gate -> migration mutex -> short journal/store writes.
        // Never acquire the backup gate from a caller holding migrationLock.
        internal suspend fun <T> withMigrationLocks(block: suspend () -> T): T =
            RestoreMutationGate.mutex.withLock {
                migrationLock.withLock { block() }
            }
    }

    /**
     * Recover conservatively: keep both library entries when interrupted.
     * Never replay network calls, history writes, bridge moves or download deletion.
     */
    suspend fun recoverInterruptedMigrations() = withMigrationLocks {
        recoverLocked()
    }

    /** Explicit local retry. Never delete or replace unreadable recovery files. */
    suspend fun retryInterruptedMigrations(context: android.content.Context) = withMigrationLocks {
        TakimiMigrationJournal.init(context.applicationContext)
        TakimiChapterBridgeStore.init(context.applicationContext)
        eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore.init(context.applicationContext)
        recoverLocked()
    }

    internal suspend fun recoverLocked() {
        check(TakimiMigrationJournal.recoveryStatus().available) { "Migration journal is unavailable" }
        check(TakimiChapterBridgeStore.isStorageAvailable()) { "Chapter bridge storage is unavailable" }
        val getManga = Injekt.get<GetManga>()
        for (entry in TakimiMigrationJournal.pending()) {
            currentCoroutineContext().ensureActive()
            val original = getManga.awaitStrict(entry.original.id) ?: continue
            val destination = getManga.awaitStrict(entry.destination.id) ?: continue
            if (!entry.original.matches(original) || !entry.destination.matches(destination)) continue
            fun recoveryAction(from: Manga, to: Manga) = MigrationRecoveryPolicy.action(
                entry,
                from.favorite,
                from.dateAdded,
                to.favorite,
                to.dateAdded,
                // KMK -->
                originalRevision = from.version,
                destinationRevision = to.version,
                // KMK <--
            )
            val action = recoveryAction(original, destination)
            if (action == MigrationRecoveryPolicy.Action.KEEP_PENDING) continue
            // KMK -->
            var expectedOriginal = original.migrationLibraryStamp()
            val expectedDestination = destination.migrationLibraryStamp()
            fun ownershipUnchanged(from: Manga, to: Manga): Boolean =
                MigrationRecoveryPolicy.matchesObservedOwnership(
                    expectedOriginal,
                    expectedDestination,
                    from.migrationLibraryStamp(),
                    to.migrationLibraryStamp(),
                )
            suspend fun ownershipStillCurrent(): Boolean {
                currentCoroutineContext().ensureActive()
                val from = getManga.awaitStrict(entry.original.id) ?: return false
                val to = getManga.awaitStrict(entry.destination.id) ?: return false
                return ownershipUnchanged(from, to)
            }
            // KMK <--
            if (action == MigrationRecoveryPolicy.Action.RESTORE_ORIGINAL) {
                val restored = Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    val liveOriginal = getManga.awaitStrict(original.id) ?: return@await null
                    val liveDestination = getManga.awaitStrict(destination.id) ?: return@await null
                    // KMK -->
                    if (!ownershipUnchanged(liveOriginal, liveDestination) ||
                        recoveryAction(liveOriginal, liveDestination) != MigrationRecoveryPolicy.Action.RESTORE_ORIGINAL
                    ) {
                        return@await null
                    }
                    // KMK <--
                    currentCoroutineContext().ensureActive()
                    check(updateManga.await(MangaUpdate(id = original.id, favorite = true, dateAdded = entry.originalDateAdded)))
                    val saved = getManga.awaitStrict(original.id)
                    check(saved != null && entry.original.matches(saved) && saved.favorite && saved.dateAdded == entry.originalDateAdded)
                    // KMK -->
                    checkNotNull(saved).migrationLibraryStamp()
                    // KMK <--
                }
                // KMK -->
                expectedOriginal = restored ?: continue
                // KMK <--
            }
            // KMK -->
            val bridge = entry.originalBridge
            if (entry.replace && bridge != null) {
                // Keep the ownership check and graph repair on the same database snapshot.
                // An interrupted file write is still recoverable from the pending journal.
                val confirmed = Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    if (!ownershipStillCurrent() || !TakimiChapterBridgeStore.isStorageAvailable()) return@await false
                    val donor = getManga.awaitStrict(bridge.bridgeMangaId) ?: return@await false
                    if (bridge.primaryMangaId != original.id || donor.source != bridge.bridgeSourceId ||
                        donor.url != bridge.bridgeUrl
                    ) {
                        return@await false
                    }
                    val live = TakimiChapterBridgeStore.getLinkForBridge(donor.id)
                    if (live != null && (live.bridgeSourceId != donor.source || live.bridgeUrl != donor.url)) return@await false
                    val verifiedRetirement = donor.id == destination.id && destination.favorite &&
                        entry.stage.ordinal >= TakimiMigrationJournal.Stage.METADATA_SAVED.ordinal &&
                        eu.kanade.tachiyomi.ui.manga.BridgeRecoveryPolicy.hasVerifiedDonorReads(
                            bridge,
                            donor,
                            getChaptersByMangaId.awaitStrict(donor.id, applyFilter = false),
                        )
                    currentCoroutineContext().ensureActive()
                    when {
                        // A stale .bak can still name the original owner after SQL committed.
                        // Keep that conflict pending. Never replay a move or a retirement.
                        action == MigrationRecoveryPolicy.Action.FINISH -> {
                            if (donor.id == destination.id) live == null && verifiedRetirement else live?.primaryMangaId == destination.id
                        }
                        !MigrationRecoveryPolicy.mayHaveMovedBridge(entry) -> live?.primaryMangaId == original.id
                        else -> TakimiChapterBridgeStore.restoreInterruptedMigration(bridge, destination.id, verifiedRetirement)
                    }
                }
                if (!confirmed) {
                    logcat(LogPriority.WARN) { "Bridge recovery blocked" }
                    continue
                }
            }
            // Retain the destination and all copied data. Optional cleanup never replays.
            if (!ownershipStillCurrent()) continue
            // KMK <--
            check(TakimiMigrationJournal.finish(entry)) { "Unable to clear recovered migration checkpoint" }
        }
    }

    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // KMK -->
        presetFlags: Set<MigrationFlag>? = null,
        // KMK <--
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ) = migrateWithLock(current, target, replace, presetFlags, throttleFunc, requireUniqueIdentity = false)

    /** A Radar result identifies a work by source and URL, not a user-selected local duplicate. */
    suspend fun migrateVerifiedRadar(current: Manga, target: Manga, presetFlags: Set<MigrationFlag>, replace: Boolean = true) =
        migrateWithLock(current, target, replace, presetFlags, {}, requireUniqueIdentity = true)

    // KMK -->
    /** Local comparison only. The normal source refresh still runs before any move is committed. */
    internal suspend fun previewMove(current: Manga, target: Manga, byNumber: Boolean): ChapterMoveReview {
        require(current.id != target.id)
        return ChapterMovePlan.prepare(
            getChaptersByMangaId.awaitStrict(current.id, applyFilter = false),
            getChaptersByMangaId.awaitStrict(target.id, applyFilter = false),
            current.source == target.source,
            byNumber,
        ).review
    }

    /** Deliberately separate from automatic repair, normal replacement, copy and persistent preferences. */
    internal suspend fun moveByNumber(
        current: Manga,
        target: Manga,
        flags: Set<MigrationFlag>,
        approval: ChapterMoveReview,
        radar: Boolean = false,
        throttleFunc: suspend () -> Unit = {},
    ) {
        require(approval.byNumber && approval.canMove)
        val moveFlags = flags + MigrationFlag.CHAPTER - MigrationFlag.REMOVE_DOWNLOAD
        migrateWithLock(current, target, true, moveFlags, throttleFunc, requireUniqueIdentity = radar, approval = approval)
    }
    // KMK <--

    private suspend fun migrateWithLock(
        current: Manga,
        target: Manga,
        replace: Boolean,
        presetFlags: Set<MigrationFlag>?,
        throttleFunc: suspend () -> Unit,
        requireUniqueIdentity: Boolean,
        // KMK -->
        approval: ChapterMoveReview? = null,
        // KMK <--
    ) {
        val metric = if (replace) eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.MIGRATION_MOVE else eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.MIGRATION_COPY
        val timing = eu.kanade.tachiyomi.data.library.TakimiTimings.begin(metric)
        try {
            // KMK -->
            migrateMeasured(current, target, replace, presetFlags, throttleFunc, requireUniqueIdentity, approval, collectReasons = timing != null)
            eu.kanade.tachiyomi.data.library.TakimiTimings.finish(
                timing,
                dataPath = approval?.let { "confirmed_numbers" },
                reasonCounts = approval?.let {
                    mapOf(
                        "number_matches" to it.numberMatches,
                        "unmatched_reads" to it.read - it.keptRead,
                        "unmatched_bookmarks" to it.bookmarks - it.keptBookmarks,
                        "unfinished_page" to it.lostPositions,
                    )
                },
            )
        } catch (e: StaleChapterReview) {
            eu.kanade.tachiyomi.data.library.TakimiTimings.finish(timing, "review_changed")
            throw e
            // KMK <--
        } catch (e: ChapterProgressConflict) {
            // KMK -->
            eu.kanade.tachiyomi.data.library.TakimiTimings.finish(
                timing,
                "chapter_progress_conflict",
                units = e.chapters,
                reasonCounts = e.reasonCounts,
            )
            // KMK <--
            throw e
        } catch (e: CancellationException) {
            eu.kanade.tachiyomi.data.library.TakimiTimings.finish(timing, "cancelled")
            throw e
        } catch (e: Throwable) {
            eu.kanade.tachiyomi.data.library.TakimiTimings.finish(timing, "threw")
            throw e
        }
    }

    private suspend fun migrateMeasured(
        current: Manga,
        target: Manga,
        replace: Boolean,
        presetFlags: Set<MigrationFlag>?,
        throttleFunc: suspend () -> Unit,
        requireUniqueIdentity: Boolean,
        // KMK -->
        approval: ChapterMoveReview?,
        collectReasons: Boolean,
        // KMK <--
    ) {
        require(current.id != target.id) { "Cannot migrate a manga into itself" }
        val getManga = Injekt.get<GetManga>()
        val originalIdentity = TakimiMigrationJournal.Identity(current.id, current.source, current.url)
        val destinationIdentity = TakimiMigrationJournal.Identity(target.id, target.source, target.url)
        val targetSource = sourceManager.get(target.source)
        val recoveryStatus = TakimiMigrationJournal.recoveryStatus()
        // Only speculate when no recovery is needed. Preserve recover-first
        // behavior for unfinished migrations and special source implementations.
        val preparation = if (
            recoveryStatus.available && recoveryStatus.pendingCount == 0 &&
            targetSource is HttpSource && targetSource !is EHentai && targetSource !is MergedSource
        ) {
            val original = getManga.awaitStrict(current.id)
            val destination = getManga.awaitStrict(target.id)
            if (original != null && destination != null && original.favorite &&
                originalIdentity.matches(original) && destinationIdentity.matches(destination)
            ) {
                original.migrationLibraryStamp() to updateMangaFromRemote.prepareMigrationRefresh(targetSource, destination, throttleFunc)
            } else {
                null
            }
        } else {
            null
        }

        withMigrationLocks {
            recoverLocked()
            val original = getManga.awaitStrict(current.id) ?: error("Migration original is missing")
            val destination = getManga.awaitStrict(target.id) ?: error("Migration destination is missing")
            check(
                originalIdentity.matches(original) && destinationIdentity.matches(destination),
            ) {
                "Migration identity changed"
            }
            check(original.favorite) { "Migration original is no longer in the library" }
            if (requireUniqueIdentity) {
                check(
                    getManga.awaitAllExact(original.url, original.source).singleOrNull()?.id == original.id &&
                        getManga.awaitAllExact(destination.url, destination.source).singleOrNull()?.id == destination.id,
                ) { "Radar migration identity is ambiguous" }
            }
            val prepared = preparation?.second
            if (preparation != null && prepared != null) {
                check(preparation.first == original.migrationLibraryStamp()) {
                    "Original library state changed during fetch; retry"
                }
                check(prepared.manga == destination && sourceManager.get(destination.source) === prepared.source) {
                    "Migration target changed during fetch"
                }
            }
            // KMK -->
            migrateLocked(original, destination, replace, presetFlags, throttleFunc, requireUniqueIdentity, prepared, approval, collectReasons)
            // KMK <--
        }
    }

    private suspend fun migrateLocked(
        current: Manga,
        target: Manga,
        replace: Boolean,
        presetFlags: Set<MigrationFlag>?,
        throttleFunc: suspend () -> Unit,
        requireUniqueIdentity: Boolean,
        preparedRefresh: UpdateMangaFromRemote.PreparedMigrationRefresh?,
        // KMK -->
        approval: ChapterMoveReview?,
        collectReasons: Boolean,
        // KMK <--
    ) {
        val targetSource = sourceManager.get(target.source) ?: error("Migration target source is unavailable")
        val currentSource = sourceManager.get(current.source)
        val flags = /* KMK --> */ presetFlags ?: /* KMK <-- */ sourcePreferences.migrationFlags().get()

        val getManga = Injekt.get<GetManga>()
        val freshOriginal = getManga.awaitStrict(current.id) ?: error("Migration original is missing")
        val freshDestination = getManga.awaitStrict(target.id) ?: error("Migration destination is missing")
        val originalIdentity = TakimiMigrationJournal.Identity(current.id, current.source, current.url)
        val destinationIdentity = TakimiMigrationJournal.Identity(target.id, target.source, target.url)
        // KMK -->
        val originalStamp = current.migrationLibraryStamp()
        val destinationStamp = target.migrationLibraryStamp(stagingDestination = true)
        fun requireUnstagedLibrary(from: Manga, to: Manga) {
            check(originalStamp == from.migrationLibraryStamp() && destinationStamp == to.migrationLibraryStamp(stagingDestination = true) && from.favorite) {
                "Library state changed during migration; retry"
            }
        }
        requireUnstagedLibrary(freshOriginal, freshDestination)
        // KMK <--
        val stagedDateAdded = when {
            freshDestination.favorite && freshDestination.dateAdded > 0L && replace && freshOriginal.dateAdded > 0L ->
                minOf(freshDestination.dateAdded, freshOriginal.dateAdded)
            freshDestination.favorite && freshDestination.dateAdded > 0L -> freshDestination.dateAdded
            replace -> freshOriginal.dateAdded
            else -> Instant.now().toEpochMilli()
        }
        var checkpoint = TakimiMigrationJournal.Entry(
            originalIdentity, destinationIdentity, replace, MigrationFlag.toBit(flags),
            freshOriginal.dateAdded, freshOriginal.favorite,
            originalBridge = TakimiChapterBridgeStore.getLinkForPrimary(current.id),
            operationId = java.util.UUID.randomUUID().toString(),
            destinationFavoriteBefore = freshDestination.favorite,
            destinationDateAddedBefore = freshDestination.dateAdded,
            destinationDateAddedAfter = stagedDateAdded,
            // KMK -->
            originalRevision = freshOriginal.version,
            // KMK <--
        )
        if (!TakimiMigrationJournal.begin(checkpoint)) {
            // KMK -->
            logcat(LogPriority.ERROR) { "Migration journal unavailable or overlapping unfinished migration" }
            // KMK <--
            error("Migration journal unavailable or overlapping unfinished migration")
        }
        // KMK -->
        fun advance(stage: TakimiMigrationJournal.Stage, destinationRevision: Long? = null) {
            checkpoint = TakimiMigrationJournal.advance(checkpoint, stage, destinationRevision)
                ?: error("Unable to persist migration checkpoint")
        }
        // KMK <--
        try {
            val originalBridge = checkpoint.originalBridge
            if (replace && originalBridge != null) {
                val donor = getManga.awaitStrict(originalBridge.bridgeMangaId)
                check(
                    donor != null && donor.source == originalBridge.bridgeSourceId &&
                        donor.url == originalBridge.bridgeUrl,
                ) { "Bridge donor identity changed" }
            }
            val retiringBridge = originalBridge?.takeIf { replace && it.bridgeMangaId == target.id }
            check(retiringBridge != null || TakimiChapterBridgeStore.canMigratePrimary(current.id, target.id, replace)) {
                "Migration would conflict with an active chapter bridge"
            }
            // KMK -->
            // The ordinary HTTP path was fetched before acquiring the global gate.
            // Special sources retain the original gated preparation path.
            val refresh = preparedRefresh ?: updateMangaFromRemote.prepareMigrationRefresh(targetSource, target, throttleFunc)
            requireUnstagedLibrary(
                checkNotNull(getManga.awaitStrict(current.id)),
                checkNotNull(getManga.awaitStrict(target.id)),
            )
            updateMangaFromRemote.applyMigrationRefresh(refresh)

            // Revalidate again before copying progress.
            requireUnstagedLibrary(
                checkNotNull(getManga.awaitStrict(current.id)),
                checkNotNull(getManga.awaitStrict(target.id)),
            )
            // KMK <--

            if (retiringBridge != null) {
                check(MigrationFlag.CHAPTER in flags) { "Donor promotion requires chapter migration" }
                check(
                    TakimiChapterBridgeStore.canRetireIntoDonor(
                        retiringBridge,
                        target,
                        getChaptersByMangaId.awaitStrict(target.id, applyFilter = false),
                    ),
                ) { "Donor progress is not fully verified" }
            }

            if (replace && MigrationFlag.CHAPTER !in flags) {
                val sourceChapters = getChaptersByMangaId.awaitStrict(current.id, applyFilter = false)
                check(sourceChapters.none { it.read || it.bookmark || it.lastPageRead > 0L }) {
                    "Enable chapter transfer or use Copy to preserve reading progress"
                }
            }

            // Update chapters read, bookmark and dateFetch
            // KMK -->
            var numberedPlan: ChapterMovePlan? = null
            // KMK <--
            var sourceHistorySnapshot: Map<Long, tachiyomi.domain.history.model.History>? = null
            var copiedHistoryTimestamps = emptyList<HistoryUpdate>()
            if (MigrationFlag.CHAPTER in flags) {
                val prevMangaChapters = getChaptersByMangaId.awaitStrict(current.id, applyFilter = false)
                val mangaChapters = getChaptersByMangaId.awaitStrict(target.id, applyFilter = false)

                check(mangaChapters.isNotEmpty() || prevMangaChapters.isEmpty()) {
                    "Migration target has no chapters"
                }
                // KMK -->
                if (approval != null) {
                    val plan = ChapterMovePlan.prepare(prevMangaChapters, mangaChapters, current.source == target.source, byNumber = true)
                    if (!plan.authorizedBy(approval)) {
                        TakimiMigrationJournal.finish(checkpoint)
                        throw StaleChapterReview()
                    }
                    numberedPlan = plan
                } else if (replace) {
                    // KMK <--
                    val uncovered = ChapterMigrationPlan.uncoveredProgress(
                        prevMangaChapters,
                        mangaChapters,
                        current.source == target.source,
                        // KMK -->
                        alignDefaultVolume = true,
                    )
                    if (uncovered.isNotEmpty()) {
                        // No progress, ownership or bridge changes have started. A clean refusal
                        // must not block the next copy, sync or backup as an interrupted move.
                        if (!TakimiMigrationJournal.finish(checkpoint)) {
                            logcat(LogPriority.WARN) { "Preflight journal cleanup deferred" }
                        }
                        // KMK <--
                        throw ChapterProgressConflict(
                            uncovered.size,
                            prevMangaChapters.count { it.id in uncovered && !it.read && it.lastPageRead > 0L },
                            // KMK -->
                            if (collectReasons) {
                                ChapterMigrationPlan.conflictCounts(prevMangaChapters, mangaChapters, uncovered)
                            } else {
                                null
                            },
                            ChapterMovePlan.prepare(prevMangaChapters, mangaChapters, current.source == target.source, byNumber = true).review,
                            // KMK <--
                        )
                    }
                }
                val historyUpdates = mutableListOf<HistoryUpdate>()
                val targetHistoryByChapter = getHistory.await(target.id).associateBy { it.chapterId }
                val prevHistoryList = getHistory.await(current.id).associateBy { it.chapterId }
                // KMK -->
                val matches = numberedPlan?.matches
                    ?: ChapterMigrationPlan.resolve(prevMangaChapters, mangaChapters, alignDefaultVolume = true)
                // KMK <--
                // Avoid duplicating accumulated reading time across multiple target versions.
                val exactUsage = matches
                    .filter { it.evidence?.mode == ChapterCoverage.Mode.EXACT }
                    .flatMap { it.sourceChapters.map { source -> source.id } }
                    .groupingBy { it }.eachCount()

                val updatedMangaChapters = matches.map { match ->
                    val mangaChapter = match.target
                    val pageSource = ChapterMigrationPlan.pagePositionSource(match, current.source == target.source)
                    val exactSource = match.sourceChapters.singleOrNull()
                        ?.takeIf { match.evidence?.mode == ChapterCoverage.Mode.EXACT }
                    exactSource?.takeIf { exactUsage[it.id] == 1 }
                        ?.let { prevHistoryList[it.id] }
                        ?.takeIf { previous ->
                            val existing = targetHistoryByChapter[mangaChapter.id]?.readAt
                            existing == null || previous.readAt?.let { it > existing } == true
                        }
                        ?.let { previous ->
                            historyUpdates += HistoryUpdate(
                                mangaChapter.id,
                                previous.readAt ?: return@let,
                                0L,
                            )
                        }

                    mangaChapter.copy(
                        read = match.read,
                        bookmark = match.bookmark,
                        dateFetch = exactSource?.dateFetch ?: mangaChapter.dateFetch,
                        lastPageRead = maxOf(mangaChapter.lastPageRead, pageSource?.lastPageRead ?: 0L),
                    )
                }

                val originalTargets = mangaChapters.associateBy { it.id }
                val chapterUpdates = updatedMangaChapters.mapNotNull { expected ->
                    val previous = originalTargets.getValue(expected.id)
                    ChapterMigrationPlan.progressUpdate(previous, expected, copyDateFetch = true)
                }
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    // KMK -->
                    requireUnstagedLibrary(
                        checkNotNull(getManga.awaitStrict(current.id)),
                        checkNotNull(getManga.awaitStrict(target.id)),
                    )
                    // KMK <--
                    check(
                        getChaptersByMangaId.awaitStrict(current.id, applyFilter = false) == prevMangaChapters &&
                            getChaptersByMangaId.awaitStrict(target.id, applyFilter = false) == mangaChapters,
                    ) { "Chapter state changed during migration; retry" }
                    updateChapter.awaitAllStrict(chapterUpdates)
                    val persisted = getChaptersByMangaId.awaitStrict(target.id, applyFilter = false).associateBy { it.id }
                    check(
                        updatedMangaChapters.all { expected ->
                            val actual = persisted[expected.id]
                            actual != null && (!expected.read || actual.read) &&
                                (!expected.bookmark || actual.bookmark) && actual.lastPageRead >= expected.lastPageRead
                        },
                    ) { "Migration chapter progress was not saved" }
                    check(
                        getHistory.await(current.id).associateBy { it.chapterId } == prevHistoryList &&
                            getHistory.await(target.id).associateBy { it.chapterId } == targetHistoryByChapter,
                    ) { "Reading history changed during migration; retry" }
                    // KMK -->
                    copiedHistoryTimestamps = upsertHistory.copyReadTimestamps(historyUpdates)
                    // KMK <--
                    currentCoroutineContext().ensureActive()
                    val savedHistory = getHistory.await(target.id).associateBy { it.chapterId }
                    check(
                        copiedHistoryTimestamps.all { expected ->
                            val actual = savedHistory[expected.chapterId]
                            actual != null && actual.readAt?.let { it >= expected.readAt } == true
                        },
                    ) { "Migration history was not saved" }
                }
                sourceHistorySnapshot = prevHistoryList
            }

            // Merge current categories inside the same transaction as their replacement.
            val sourceCategorySnapshot = if (MigrationFlag.CATEGORY in flags) {
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    val liveSource = checkNotNull(getManga.awaitStrict(current.id))
                    val liveTarget = checkNotNull(getManga.awaitStrict(target.id))
                    // KMK -->
                    requireUnstagedLibrary(liveSource, liveTarget)
                    // KMK <--
                    val sourceIds = getCategories.await(current.id).map { it.id }.filter { it > 0L }.toSet()
                    val targetIds = getCategories.await(target.id).map { it.id }.filter { it > 0L }.toSet()
                    val categoryIds = sourceIds + targetIds
                    if (categoryIds != targetIds) {
                        setMangaCategories.awaitStrict(target.id, categoryIds.toList())
                    }
                    currentCoroutineContext().ensureActive()
                    check(getCategories.await(target.id).map { it.id }.filter { it > 0L }.toSet() == categoryIds) {
                        "Migration categories were not saved"
                    }
                    sourceIds
                }
            } else {
                null
            }

            // Enhanced tracker migration may use the network; never hold a DB transaction around it.
            val trackRepository = Injekt.get<tachiyomi.domain.track.repository.TrackRepository>()
            val sourceTrackSnapshot = if (MigrationFlag.TRACK in flags) {
                val originalTracks = trackRepository.getTracksByMangaId(current.id).associateBy { it.trackerId }
                val destinationTracks = trackRepository.getTracksByMangaId(target.id).associateBy { it.trackerId }
                if (replace) {
                    check(
                        originalTracks.all { (id, sourceTrack) ->
                            destinationTracks[id]?.let {
                                tachiyomi.domain.track.service.TrackMigrationPolicy.canRetainDestination(sourceTrack, it)
                            } != false
                        },
                    ) { "Tracker binding or progress conflict; resolve tracking before replacement" }
                }
                val existingTrackerIds = destinationTracks.keys
                val missingTracks = originalTracks.values
                    .filterNot { it.trackerId in existingTrackerIds }.mapNotNull { track ->
                        val updatedTrack = track.copy(mangaId = target.id)

                        val service = enhancedServices
                            .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }

                        val prepared = if (service != null) {
                            service.migrateTrack(updatedTrack, target, targetSource)
                        } else {
                            updatedTrack
                        }
                        check(prepared != null || !replace) { "Tracker cannot be transferred to destination source" }
                        if (prepared != null) {
                            check(tachiyomi.domain.track.service.TrackMigrationPolicy.isPreparedFor(prepared, track, target.id)) {
                                "Prepared tracker identity changed"
                            }
                            if (replace) {
                                check(
                                    prepared.lastChapterRead.isFinite() &&
                                        track.lastChapterRead.isFinite() &&
                                        prepared.lastChapterRead >= track.lastChapterRead,
                                ) { "Prepared tracker would lose reading progress" }
                            }
                        }
                        prepared
                    }
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    val liveSource = checkNotNull(getManga.awaitStrict(current.id))
                    val liveTarget = checkNotNull(getManga.awaitStrict(target.id))
                    // KMK -->
                    requireUnstagedLibrary(liveSource, liveTarget)
                    // KMK <--
                    check(
                        trackRepository.getTracksByMangaId(current.id).associateBy { it.trackerId } == originalTracks &&
                            trackRepository.getTracksByMangaId(target.id).associateBy { it.trackerId } == destinationTracks,
                    ) { "Trackers changed during migration; retry" }
                    if (missingTracks.isNotEmpty()) trackRepository.insertAll(missingTracks)
                    val saved = trackRepository.getTracksByMangaId(target.id).associateBy { it.trackerId }
                    check(
                        missingTracks.all { expected ->
                            saved[expected.trackerId]?.let { actual -> actual.copy(id = expected.id) == expected } == true
                        } &&
                            destinationTracks.all { (id, track) -> saved[id] == track },
                    ) { "Migration trackers were not saved" }
                    saved
                }.let { saved -> originalTracks to saved }
            } else {
                null
            }

            // Update custom cover (recheck if custom cover exists)
            if (MigrationFlag.CUSTOM_COVER in flags && current.hasCustomCover()) {
                if (!target.hasCustomCover()) {
                    coverCache.getCustomCoverFile(current.id).inputStream().use { stream ->
                        coverCache.setCustomCoverToCache(target, stream)
                    }
                    val copiedCover = coverCache.getCustomCoverFile(target.id)
                    check(copiedCover.isFile && copiedCover.length() > 0L) {
                        "Migration custom cover was not saved"
                    }
                }
            }

            val currentMangaUpdate = MangaUpdate(
                id = current.id,
                favorite = false,
                dateAdded = 0,
            )
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(
                id = target.id,
                favorite = true,
                chapterFlags = current.chapterFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags },
                // KMK <--
                viewerFlags = current.viewerFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags },
                // KMK <--
                dateAdded = stagedDateAdded,
                notes = if (MigrationFlag.NOTES in flags) {
                    // KMK -->
                    eu.kanade.tachiyomi.ui.manga.mergeMigrationNotes(target.notes, current.notes)
                    // KMK <--
                } else {
                    null
                },
            )

            val sourceChaptersForBm = getChaptersByMangaId.awaitStrict(current.id, applyFilter = false)
            val targetChaptersForBm = getChaptersByMangaId.awaitStrict(target.id, applyFilter = false)
            check(
                eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore.migrateVerifiedPages(
                    current.id,
                    target.id,
                    sourceChaptersForBm,
                    targetChaptersForBm,
                    current.source == target.source,
                    replace = false,
                    requireComplete = replace,
                ),
            ) { "Some page bookmarks cannot be transferred safely; use Copy instead" }
            currentCoroutineContext().ensureActive()
            check(
                if (retiringBridge != null) {
                    TakimiChapterBridgeStore.canRetireIntoDonor(retiringBridge, target, targetChaptersForBm)
                } else {
                    TakimiChapterBridgeStore.canMigratePrimary(current.id, target.id, replace)
                },
            ) { "Chapter bridge changed during migration" }
            // Stage the destination first. Keep the original in the library until the bridge and metadata are saved.
            // KMK -->
            val stagedDestinationStamp = Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                // KMK <--
                val liveSource = checkNotNull(getManga.awaitStrict(current.id))
                val liveTarget = checkNotNull(getManga.awaitStrict(target.id))
                // KMK -->
                requireUnstagedLibrary(liveSource, liveTarget)
                // KMK <--
                if (MigrationFlag.NOTES in flags) {
                    check(liveSource.notes == current.notes && liveTarget.notes == target.notes) {
                        "Notes changed during migration; retry"
                    }
                }
                if (MigrationFlag.EXTRA in flags) {
                    check(
                        liveSource.chapterFlags == current.chapterFlags && liveSource.viewerFlags == current.viewerFlags &&
                            liveTarget.chapterFlags == target.chapterFlags && liveTarget.viewerFlags == target.viewerFlags,
                    ) { "Reader settings changed during migration; retry" }
                }
                check(updateManga.await(targetMangaUpdate)) {
                    "Unable to save migrated library entry"
                }
                val savedTarget = getManga.awaitStrict(target.id) ?: error("Missing migrated destination")
                check(
                    destinationIdentity.matches(savedTarget) && savedTarget.favorite &&
                        (targetMangaUpdate.dateAdded == null || savedTarget.dateAdded == targetMangaUpdate.dateAdded) &&
                        (targetMangaUpdate.notes == null || savedTarget.notes == targetMangaUpdate.notes) &&
                        (targetMangaUpdate.chapterFlags == null || savedTarget.chapterFlags == targetMangaUpdate.chapterFlags) &&
                        (targetMangaUpdate.viewerFlags == null || savedTarget.viewerFlags == targetMangaUpdate.viewerFlags),
                ) { "Migration destination metadata was not saved" }
                // KMK -->
                savedTarget.migrationLibraryStamp()
                // KMK <--
            }
            // KMK -->
            advance(TakimiMigrationJournal.Stage.DESTINATION_SAVED, stagedDestinationStamp.revision)
            val sourceMetadata = if (replace) MigrationMetadata.load(current.id) else null
            // KMK <--
            // TakimiSU -->
            runCatching {
                check(eu.kanade.tachiyomi.ui.manga.MangaNotesStore.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save MangaNotesStore migration state" }
                check(eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save TakimiMetadataStore migration state" }
                check(eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save TakimiScanEnhancer migration state" }
                check(eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save TakimiScanlatorPinStore migration state" }
                check(
                    eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit.migrateMangaId(
                        current.id,
                        target.id,
                        replace = false,
                        from = current,
                        to = target,
                        targetCategories = getCategories.await(target.id).map { it.id }.toSet(),
                    ),
                ) { "Unable to save TakimiLibraryAudit migration state" }
                check(eu.kanade.tachiyomi.ui.library.TakimiMarathonStore.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save TakimiMarathonStore migration state" }
                check(eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine.migrateMangaId(current.id, target.id, replace = false)) { "Unable to save TakimiCategoryRuleEngine migration state" }
                advance(TakimiMigrationJournal.Stage.METADATA_SAVED)
                check(
                    if (retiringBridge != null) {
                        val savedDonor = getManga.awaitStrict(target.id) ?: error("Missing migrated donor")
                        TakimiChapterBridgeStore.retireIntoDonor(
                            retiringBridge,
                            savedDonor,
                            getChaptersByMangaId.awaitStrict(target.id, applyFilter = false),
                        )
                    } else {
                        TakimiChapterBridgeStore.migratePrimaryMangaIdChecked(current.id, target.id, replace, originalBridge)
                    },
                ) { "Unable to persist migrated chapter bridge" }
                advance(TakimiMigrationJournal.Stage.BRIDGE_SAVED)
                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateManga(target.id)
                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateCache()
                eu.kanade.tachiyomi.ui.manga.SourceRadar.clearCacheForManga(target.id)
                if (replace) {
                    eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateManga(current.id)
                    eu.kanade.tachiyomi.ui.manga.SourceRadar.clearCacheForManga(current.id)
                    eu.kanade.tachiyomi.ui.manga.SourceRadar.clearBrokenError(current.id)
                }
            }.getOrThrow()
            currentCoroutineContext().ensureActive()
            // KMK -->
            val stagedMetadata = if (replace) MigrationMetadata.current(target.id) else null
            fun metadataUnchanged() = sourceMetadata == MigrationMetadata.current(current.id) &&
                stagedMetadata == MigrationMetadata.current(target.id)

            val removedLibraryState = if (currentMangaUpdate != null) {
                // KMK <--
                // The last read and removal must share a DB transaction. Do not let
                // a failed query masquerade as an empty chapter list.
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    val original = checkNotNull(mangasQueries.getMangaById(current.id, MangaMapper::mapManga).executeAsOneOrNull())
                    val destination = checkNotNull(mangasQueries.getMangaById(target.id, MangaMapper::mapManga).executeAsOneOrNull())
                    // KMK -->
                    check(
                        originalStamp == original.migrationLibraryStamp() &&
                            stagedDestinationStamp == destination.migrationLibraryStamp() &&
                            original.favorite && destination.favorite,
                    ) { "Library identity or favorite state changed during migration" }
                    // KMK <--
                    if (requireUniqueIdentity) {
                        val exactOriginal = mangasQueries.getAllByUrlAndSource(current.url, current.source, MangaMapper::mapManga).executeAsList()
                        val exactDestination = mangasQueries.getAllByUrlAndSource(target.url, target.source, MangaMapper::mapManga).executeAsList()
                        check(exactOriginal.singleOrNull()?.id == current.id && exactDestination.singleOrNull()?.id == target.id) {
                            "Radar migration identity became ambiguous; original retained"
                        }
                    }
                    check(original.dateAdded == current.dateAdded && destination.dateAdded == targetMangaUpdate.dateAdded) {
                        "Library date changed during migration"
                    }
                    if (MigrationFlag.NOTES in flags) {
                        check(original.notes == current.notes && destination.notes == targetMangaUpdate.notes) {
                            "Notes changed during migration; retry"
                        }
                    }
                    if (MigrationFlag.EXTRA in flags) {
                        check(
                            original.chapterFlags == current.chapterFlags && original.viewerFlags == current.viewerFlags &&
                                destination.chapterFlags == targetMangaUpdate.chapterFlags &&
                                destination.viewerFlags == targetMangaUpdate.viewerFlags,
                        ) { "Reader settings changed during migration; retry" }
                    }
                    sourceHistorySnapshot?.let { expected ->
                        check(getHistory.await(current.id).associateBy { it.chapterId } == expected) {
                            "Original reading history changed during migration; retry"
                        }
                        val destinationHistory = getHistory.await(target.id).associateBy { it.chapterId }
                        check(
                            copiedHistoryTimestamps.all { update ->
                                destinationHistory[update.chapterId]?.readAt?.let { it >= update.readAt } == true
                            },
                        ) { "Destination reading history changed during migration; retry" }
                    }
                    if (sourceTrackSnapshot != null) {
                        check(
                            trackRepository.getTracksByMangaId(current.id).associateBy { it.trackerId } == sourceTrackSnapshot.first &&
                                trackRepository.getTracksByMangaId(target.id).associateBy { it.trackerId } == sourceTrackSnapshot.second,
                        ) { "Trackers changed during migration; retry" }
                    }
                    if (sourceCategorySnapshot != null) {
                        check(
                            getCategories.await(current.id).map { it.id }.filter { it > 0L }.toSet() == sourceCategorySnapshot &&
                                getCategories.await(target.id).map { it.id }.toSet().containsAll(sourceCategorySnapshot),
                        ) { "Categories changed during migration; retry" }
                    }
                    if (MigrationFlag.CHAPTER in flags) {
                        val latestSource = getChaptersByMangaId.awaitStrict(current.id, applyFilter = false)
                        val latestTarget = getChaptersByMangaId.awaitStrict(target.id, applyFilter = false)
                        // KMK -->
                        val verified = numberedPlan?.saved(latestSource, latestTarget)
                            ?: ChapterMigrationPlan.uncoveredPersistedProgress(
                                latestSource,
                                latestTarget,
                                current.source == target.source,
                                alignDefaultVolume = true,
                            ).isEmpty()
                        check(verified) { "Chapter progress changed during migration" }
                        // KMK <--
                        check(latestSource == sourceChaptersForBm) { "Source chapters changed during migration; retry" }
                    } else {
                        check(
                            getChaptersByMangaId.awaitStrict(current.id, applyFilter = false).none {
                                it.read || it.bookmark || it.lastPageRead > 0L
                            },
                        ) { "Reading progress changed; enable chapter transfer or use Copy" }
                    }
                    currentCoroutineContext().ensureActive()
                    // KMK -->
                    check(metadataUnchanged()) {
                        "Local reader settings or metadata changed during migration. Original retained."
                    }
                    // KMK <--
                    check(updateManga.await(currentMangaUpdate)) { "Unable to remove original library entry" }
                    // KMK -->
                    val removed = checkNotNull(mangasQueries.getMangaById(current.id, MangaMapper::mapManga).executeAsOneOrNull())
                    check(!removed.favorite && removed.dateAdded == 0L && originalIdentity.matches(removed)) {
                        "Original library entry was not removed"
                    }
                    check(metadataUnchanged()) {
                        "Local metadata changed while removing the original"
                    }
                    // Keep the last verified checkpoint inside the same rollback boundary.
                    check(removed.version == current.version + 1L)
                    advance(TakimiMigrationJournal.Stage.ORIGINAL_REMOVED)
                    currentCoroutineContext().ensureActive()
                    check(metadataUnchanged())
                    removed to destination
                    // KMK <--
                }
            } else {
                null
            }
            // KMK --> Copies never enter the SQL removal transaction.
            if (removedLibraryState == null) advance(TakimiMigrationJournal.Stage.ORIGINAL_REMOVED)
            // KMK <--
            check(TakimiMigrationJournal.finish(checkpoint)) { "Unable to clear migration checkpoint" }
            // KMK -->
            // Optional cleanup is not part of journal recovery and must never replay.
            // A retained or partially deleted folder must not turn a committed migration
            // into a failed migration that the user is encouraged to repeat.
            if (removedLibraryState != null && MigrationFlag.REMOVE_DOWNLOAD in flags) {
                val cleared = try {
                    currentSource != null && removedLibraryState.first.ogTitle == current.ogTitle &&
                        downloadManager.cleanupMigratedDownloads(removedLibraryState.first, removedLibraryState.second, currentSource)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (!cleared) {
                    logcat(LogPriority.WARN) { "Migration download cleanup skipped or incomplete" }
                    withUIContext {
                        // UI delivery cannot invalidate an already committed transfer.
                        runCatching { Injekt.get<android.app.Application>().toast(KMR.strings.takimi_migration_downloads_retained) }
                    }
                }
            }
            // KMK <--
            // Reconciliation may retire a bridge, so run it only after recovery no longer
            // needs the moved graph. A post-commit reconciliation failure is not a failed migration.
            try {
                eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.reconcileBridgeForPrimary(target.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // KMK -->
                logcat(LogPriority.WARN) { "Post-migration bridge reconciliation deferred" }
                // KMK <--
            }
            // TakimiSU <--
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // KMK -->
            logcat(LogPriority.ERROR) { "Migration failed" }
            // KMK <--
            throw e
        }
    }
}
