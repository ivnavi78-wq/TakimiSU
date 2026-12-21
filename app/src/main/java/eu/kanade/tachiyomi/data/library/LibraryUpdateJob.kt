package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.AutomaticWorkPolicy
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.track.TrackStatus
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.util.system.activeNetworkState
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.md.utils.FollowStatus
import exh.md.utils.MdUtil
import exh.source.LIBRARY_UPDATE_EXCLUDED_SOURCES
import exh.source.MERGED_SOURCE_ID
import exh.source.mangaDexSourceIds
import exh.util.WorkerUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import logcat.LogPriority
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.model.GroupLibraryMode
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.InsertLibraryUpdateErrorMessages
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaForDownloading
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

@OptIn(ExperimentalAtomicApi::class)
class LibraryUpdateJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val sourceManager: SourceManager = Injekt.get()
    private val libraryPreferences: LibraryPreferences = Injekt.get()
    private val downloadManager: DownloadManager = Injekt.get()
    private val getLibraryManga: GetLibraryManga = Injekt.get()
    private val getManga: GetManga = Injekt.get()
    private val fetchInterval: FetchInterval = Injekt.get()
    private val filterChaptersForDownload: FilterChaptersForDownload = Injekt.get()
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get()

    // SY -->
    private val updateManga: UpdateManga = Injekt.get()
    private val getFavorites: GetFavorites = Injekt.get()
    private val insertFlatMetadata: InsertFlatMetadata = Injekt.get()
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get()
    private val getMergedMangaForDownloading: GetMergedMangaForDownloading = Injekt.get()
    private val getTracks: GetTracks = Injekt.get()
    private val insertTrack: InsertTrack = Injekt.get()
    private val trackerManager: TrackerManager = Injekt.get()
    private val mdList = trackerManager.mdList
    // SY <--

    private val notifier = LibraryUpdateNotifier(context, automatic = WORK_NAME_AUTO in tags)

    // KMK -->
    private val libraryUpdateStatus: LibraryUpdateStatus = Injekt.get()
    private val deleteLibraryUpdateErrors: DeleteLibraryUpdateErrors = Injekt.get()
    private var previousErrors: Map<Long, LibraryUpdateError>? = null
    private val insertLibraryUpdateErrors: InsertLibraryUpdateErrors = Injekt.get()
    private val insertLibraryUpdateErrorMessages: InsertLibraryUpdateErrorMessages = Injekt.get()
    private val chapterRepository: ChapterRepository = Injekt.get()
    // KMK <--

    private var mangaToUpdate: List<LibraryManga> = mutableListOf()
    private var releasePriorityIds: Set<Long> = emptySet()
    private var librarySize = 0
    private var selectedScopeSize = 0
    private var selectionScope: String? = null
    private val scopeExclusions = linkedMapOf<String, Int>()
    private val queueExclusions = linkedMapOf<String, Int>()

    private fun excludeFromQueue(reason: String) {
        queueExclusions[reason] = (queueExclusions[reason] ?: 0) + 1
    }
    private val deferredIdsPref by lazy {
        Injekt.get<PreferenceStore>().getStringSet("takimisu_deferred_library_updates_v1", emptySet())
    }
    private val deferredIdsLock = Any()

    private fun markDeferred(mangaId: Long) = synchronized(deferredIdsLock) {
        val ids = deferredIdsPref.get()
        val key = mangaId.toString()
        if (key !in ids) deferredIdsPref.set(ids + key)
    }

    private fun clearDeferred(mangaId: Long) = synchronized(deferredIdsLock) {
        val ids = deferredIdsPref.get()
        val key = mangaId.toString()
        if (key in ids) deferredIdsPref.set(ids - key)
    }
    private class LocalChapterUpdateException(cause: Exception) : Exception("Ошибка локальной обработки глав", cause)

    private val lastProgressNotifAtMs = AtomicLong(0L)
    private var lastShownCompletedCount = 0
    private val progressNotifMutex = Mutex()
    private val updatesBadgeMutex = Mutex()

    override suspend fun doWork(): Result = TakimiTimings.measureWorker(
        if (WORK_NAME_AUTO in tags) TakimiTimings.Metric.LIBRARY_UPDATE_AUTO else TakimiTimings.Metric.LIBRARY_UPDATE_MANUAL,
    ) {
        runMeasuredWork()
    }

    private suspend fun runMeasuredWork(): Result {
        val automatic = WORK_NAME_AUTO in tags
        if (automatic) {
            if (libraryPreferences.autoUpdateInterval().get() <= 0) return Result.success()
            // Await the WorkManager query without blocking a worker thread.
            val manualWork = context.workManager.getWorkInfosForUniqueWork(WORK_NAME_MANUAL).await()
            if (manualWork.any { !it.state.isFinished }) return Result.retry()
        }

        // Unique work names do not serialize manual and periodic workers.
        if (!workerMutex.tryLock()) return Result.retry()
        try {
            return radarNetworkGate.withLock {
                // Settings may have changed while the worker waited for Radar.
                if (automatic && (
                        libraryPreferences.autoUpdateInterval().get() <= 0 ||
                            AutomaticWorkPolicy.recentAttempt(libraryPreferences.lastUpdatedTimestamp().get(), System.currentTimeMillis())
                        )
                ) {
                    return@withLock Result.success()
                }
                try {
                    runUpdate()
                } finally {
                    lastLibraryUpdateFinishedElapsedMs = SystemClock.elapsedRealtime()
                }
            }
        } finally {
            workerMutex.unlock()
        }
    }

    private suspend fun runUpdate(): Result {
        // KMK -->
        libraryUpdateStatus.start()
        liveLibraryUpdate.clear()
        var completion = LibraryUpdateLiveProgress.Completion.FAILED

        // Everything below can fail before the per-manga progress loop ever runs (bad input data,
        // a DB error while pruning stale errors, a throw while building the queue...). The
        // status/notification cleanup therefore has to live in an outer finally: without it the
        // library banner stays pinned at "Updating library… 0%" for the whole process lifetime and
        // the progress notification is never cancelled.
        return try {
            // Request foreground execution before journal maintenance can outlast the visible activity.
            val foregroundRequestAccepted = try {
                setForegroundSafely()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Library update could not switch to foreground; continuing in background" }
                false
            }
            deleteLibraryUpdateErrors.cleanUnrelevantMangaErrors()

            val target = inputData.getString(KEY_TARGET)?.let { Target.valueOf(it) } ?: Target.CHAPTERS
            val targetMangaIds = try {
                withIOContext {
                    val selections = LibraryUpdateSelectionStore(context.filesDir)
                    LibraryUpdateSelectionStore.resolve(inputData, id, selections::read)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notifier.showSelectionReadErrorNotification()
                throw e
            }

            val categoryId = inputData.getLong(KEY_CATEGORY, -1L)
            // SY -->
            val group = inputData.getInt(KEY_GROUP, LibraryGroup.BY_DEFAULT)
            val groupExtra = inputData.getString(KEY_GROUP_EXTRA)
            // SY <--
            val diagnosticConsent = if (target == Target.CHAPTERS) LibraryUpdateSummary.begin(Injekt.get()) else null
            val planningStart = SystemClock.elapsedRealtime()
            if (tags.contains(WORK_NAME_AUTO) && target == Target.CHAPTERS && categoryId == -1L &&
                group == LibraryGroup.BY_DEFAULT && targetMangaIds == null &&
                TakimiUpdateAccelerator.isSmartWindowEnabled(Injekt.get<PreferenceStore>())
            ) {
                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.refreshCacheIfStale(force = false)
            }
            val selectionStart = SystemClock.elapsedRealtime()
            addMangaToQueue(categoryId, group, groupExtra, targetMangaIds)

            val selectionMillis = SystemClock.elapsedRealtime() - selectionStart
            // KMK <--
            withIOContext {
                try {
                    when (target) {
                        // KMK -->
                        Target.CHAPTERS -> updateChapterList(diagnosticConsent, selectionStart - planningStart, selectionMillis, foregroundRequestAccepted)
                        // KMK <--
                        // SY -->
                        Target.SYNC_FOLLOWS -> syncFollows()
                        Target.PUSH_FAVORITES -> pushFavorites()
                        // SY <--
                    }
                    // TakimiSU -->
                    // KMK -->
                    val isGlobalChapterUpdate = target == Target.CHAPTERS &&
                        categoryId == -1L && group == LibraryGroup.BY_DEFAULT &&
                        targetMangaIds == null
                    // KMK <--
                    if (target == Target.CHAPTERS) {
                        if (isGlobalChapterUpdate) libraryPreferences.lastUpdatedTimestamp().set(Instant.now().toEpochMilli())
                        val prefStore = Injekt.get<PreferenceStore>()
                        runCatching {
                            eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.runSmartAheadDownloads(context, ignoreConstraints = false)
                        }.onFailure { if (it is CancellationException) throw it }
                        if (isGlobalChapterUpdate && TakimiUpdateAccelerator.isSmartWindowEnabled(prefStore)) {
                            runCatching {
                                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.refreshCacheIfStale(force = false)
                            }.onFailure { if (it is CancellationException) throw it }
                        }
                        if (isGlobalChapterUpdate &&
                            prefStore.getBoolean(SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY, false).get()
                        ) {
                            SourceRadar.startBatchScan(automatic = true)
                        }
                    }
                    // TakimiSU <--
                    // KMK -->
                    completion = LibraryUpdateLiveProgress.Completion.COMPLETED
                    // KMK <--
                    Result.success()
                } catch (e: Exception) {
                    if (e is CancellationException) {
                        throw e
                    } else {
                        logcat(LogPriority.ERROR, e)
                        Result.failure()
                    }
                }
            }
            // KMK -->
        } catch (e: CancellationException) {
            // WorkManager cancelled this job before any manga was processed (preflight phase).
            // Propagate instead of returning success, so the work item is recorded as CANCELLED
            // rather than FINISHED and pending manga are not silently treated as up to date; the
            // finally below still clears the banner and the progress notification.
            completion = LibraryUpdateLiveProgress.Completion.CANCELLED
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure()
        } finally {
            liveLibraryUpdate.finish(completion)
            notifier.cancelProgressNotification()
            libraryUpdateStatus.stop()
        }
        // KMK <--
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifier = LibraryUpdateNotifier(context, automatic = WORK_NAME_AUTO in tags)
        return ForegroundInfo(
            Notifications.ID_LIBRARY_PROGRESS,
            notifier.progressNotificationBuilder.build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    /**
     * Adds list of manga to be updated.
     *
     * @param categoryId the ID of the category to update, or -1 if no category specified.
     */
    // KMK -->
    private suspend fun addMangaToQueue(categoryId: Long, group: Int, groupExtra: String?, targetMangaIds: Set<Long>?) {
        // KMK <--
        val libraryManga = getLibraryManga.await()
        librarySize = libraryManga.mapTo(HashSet()) { it.manga.id }.size
        selectedScopeSize = 0
        selectionScope = null
        scopeExclusions.clear()
        queueExclusions.clear()
        val target = inputData.getString(KEY_TARGET)?.let { Target.valueOf(it) } ?: Target.CHAPTERS
        val automaticChapterUpdate = WORK_NAME_AUTO in tags && target == Target.CHAPTERS
        // KMK --> The worker owns this immutable snapshot. Never clear a newer failure from the title screen.
        if (target == Target.CHAPTERS) {
            previousErrors = try {
                Injekt.get<GetLibraryUpdateErrors>().snapshot(targetMangaIds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.WARN) { "Update errors unavailable, skipping smart exclusions and error cleanup" }
                null
            }
            val favorites = libraryManga.mapTo(HashSet()) { it.manga.id.toString() }
            synchronized(deferredIdsLock) {
                val previous = deferredIdsPref.get()
                val retained = previous.intersect(favorites)
                if (retained != previous) deferredIdsPref.set(retained)
            }
        }
        val deferredIds = deferredIdsPref.get()
        // KMK <--
        // SY -->
        val groupLibraryUpdateType = libraryPreferences.groupLibraryUpdateType().get()
        // SY <--

        // KMK -->
        // Check if specific manga IDs are provided for targeted update
        if (targetMangaIds != null) {
            // Filter to only the specified manga IDs
            val selected = libraryManga.filter { it.manga.id in targetMangaIds }.distinctBy { it.manga.id }
            selectionScope = "selected_titles"
            selectedScopeSize = selected.size
            mangaToUpdate = selected.filter {
                if (it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L) {
                    excludeFromQueue("fetch_once")
                    false
                } else {
                    true
                }
            }
                .sortedByDescending { it.manga.id.toString() in deferredIds }

            notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate.asSequence().map { it.manga.source })
            return
        }
        // KMK <--

        val listToUpdate = if (categoryId != -1L) {
            selectionScope = "category"
            libraryManga.filter { categoryId in it.categories }
            // SY -->
        } else if (target == Target.CHAPTERS && !automaticChapterUpdate && group == LibraryGroup.BY_DEFAULT) {
            // An explicit whole-library refresh is not a scheduled category-filtered update.
            selectionScope = "all_library"
            libraryManga
        } else if (
            group == LibraryGroup.BY_DEFAULT ||
            groupLibraryUpdateType == GroupLibraryMode.GLOBAL ||
            (groupLibraryUpdateType == GroupLibraryMode.ALL_BUT_UNGROUPED && group == LibraryGroup.UNGROUPED)
        ) {
            // SY <--
            selectionScope = "library_categories"
            val rawIncluded = libraryPreferences.updateCategories().get().map { it.toLong() }.toSet()
            val excludedCategories = libraryPreferences.updateCategoriesExclude().get().map { it.toLong() }.toSet()
            val frozenCatId = Injekt.get<PreferenceStore>()
                .getLong(eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L)
                .get()
            val includedCategories = if (rawIncluded.isNotEmpty() && frozenCatId > 0L && frozenCatId !in excludedCategories) {
                rawIncluded + frozenCatId
            } else {
                rawIncluded
            }

            val distinctLibrary = libraryManga.distinctBy { it.manga.id }
            distinctLibrary.filter {
                val included = includedCategories.isEmpty() || it.categories.any { category -> category in includedCategories }
                val excluded = it.categories.any { category -> category in excludedCategories }
                val reason = when {
                    excluded -> "excluded_category"
                    !included -> "not_included_category"
                    else -> null
                }
                if (reason != null) scopeExclusions[reason] = (scopeExclusions[reason] ?: 0) + 1
                reason == null
            }
            // SY -->
        } else {
            selectionScope = "group"
            when (group) {
                LibraryGroup.BY_TRACK_STATUS -> {
                    val trackingExtra = groupExtra?.toIntOrNull() ?: -1
                    val tracks = getTracks.await().groupBy { it.mangaId }

                    libraryManga.filter { (manga) ->
                        // KMK --> A title can be visible in several tracker-status groups.
                        val statuses = tracks[manga.id].orEmpty().map { track ->
                            TrackStatus.parseTrackerStatus(trackerManager, track.trackerId, track.status)
                        }
                        matchesLibraryUpdateTrackingGroup(trackingExtra, statuses)
                        // KMK <--
                    }
                }

                LibraryGroup.BY_SOURCE -> {
                    // KMK --> The UI passes the real Long source ID, never an ordinal.
                    selectLibraryUpdateSourceGroup(libraryManga, groupExtra)
                    // KMK <--
                }

                LibraryGroup.BY_STATUS -> {
                    val statusExtra = groupExtra?.toLongOrNull() ?: -1
                    libraryManga.filter {
                        it.manga.status == statusExtra
                    }
                }

                LibraryGroup.UNGROUPED -> libraryManga
                else -> libraryManga
            }
            // SY <--
        }

        val restrictions = TakimiUpdateAccelerator.activeSmartRestrictions(automaticChapterUpdate, libraryPreferences.autoUpdateMangaRestrictions().get())
        val (_, fetchWindowUpperBound) = fetchInterval.getWindow(ZonedDateTime.now())
        // KMK -->
        val smartWindowActive = previousErrors != null && automaticChapterUpdate && categoryId == -1L &&
            group == LibraryGroup.BY_DEFAULT &&
            TakimiUpdateAccelerator.isSmartWindowEnabled(Injekt.get<PreferenceStore>())
        val nowForSmartWindowMs = System.currentTimeMillis()
        val failedMangaIds = previousErrors.orEmpty().keys
        // KMK <--
        val uniqueManga = listToUpdate.distinctBy { it.manga.id }
        selectedScopeSize = uniqueManga.size
        releasePriorityIds = if (smartWindowActive) {
            uniqueManga.asSequence()
                .filter {
                    it.manga.status.toInt() == SManga.ONGOING &&
                        it.manga.fetchInterval >= 0 &&
                        eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.isDueSoon(
                            mangaId = it.manga.id,
                            nowMs = nowForSmartWindowMs,
                            sourceId = it.manga.source,
                            url = it.manga.url,
                            // KMK -->
                            current = it,
                            // KMK <--
                        )
                }
                .map { it.manga.id }.toSet()
        } else {
            emptySet()
        }

        mangaToUpdate = uniqueManga
            .filter {
                when {
                    it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L -> {
                        excludeFromQueue("fetch_once")
                        false
                    }

                    MANGA_NON_COMPLETED in restrictions && it.manga.status.toInt() == SManga.COMPLETED -> {
                        excludeFromQueue("completed")
                        false
                    }

                    MANGA_HAS_UNREAD in restrictions && it.unreadCount != 0L -> {
                        excludeFromQueue("unread")
                        false
                    }

                    MANGA_NON_READ in restrictions && it.totalChapters > 0L && !it.hasStarted -> {
                        excludeFromQueue("not_started")
                        false
                    }

                    automaticChapterUpdate && it.manga.fetchInterval == -FetchInterval.MANUAL_DISABLE -> {
                        excludeFromQueue("manual_only")
                        false
                    }

                    MANGA_OUTSIDE_RELEASE_PERIOD in restrictions && it.manga.nextUpdate > fetchWindowUpperBound -> {
                        excludeFromQueue("release_period")
                        false
                    }

                    smartWindowActive && it.manga.fetchInterval >= 0 && it.manga.id !in failedMangaIds &&
                        it.manga.id.toString() !in deferredIds &&
                        eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.shouldDeferInSmartWindow(
                            mangaId = it.manga.id,
                            isOngoing = it.manga.status.toInt() == SManga.ONGOING,
                            lastUpdateMs = it.manga.lastUpdate,
                            nowMs = nowForSmartWindowMs,
                            sourceId = it.manga.source,
                            url = it.manga.url,
                            // KMK -->
                            current = it,
                            // KMK <--
                        ) -> {
                        excludeFromQueue("smart_window")
                        false
                    }

                    else -> true
                }
            }
            .sortedWith(
                compareByDescending<LibraryManga> {
                    it.manga.id in releasePriorityIds
                }.thenByDescending {
                    it.manga.id.toString() in deferredIds
                }.thenByDescending {
                    // Prediction priority is computed once above, only for automatic smart-window updates.
                    it.manga.nextUpdate <= fetchWindowUpperBound
                }.thenByDescending {
                    // Prefer manga the user has started
                    it.lastRead > 0L
                }.thenByDescending {
                    // Prefer manga that the user has most recently read
                    it.lastRead
                }.thenByDescending {
                    // Default sorting
                    it.manga.title
                },
            )

        notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate.asSequence().map { it.manga.source })

        if (queueExclusions.isNotEmpty()) {
            logcat { "Library update exclusions: $queueExclusions" }
        }
    }

    /**
     * Method that updates manga in [mangaToUpdate]. It's called in a background thread, so it's safe
     * to do heavy operations or network calls here.
     * For each manga it calls [updateManga] and updates the notification showing the current
     * progress.
     *
     * @return an observable delivering the progress of each update.
     */
    // KMK -->
    private suspend fun updateChapterList(
        diagnosticConsent: String?,
        predictionMillis: Long,
        selectionMillis: Long,
        foregroundRequestAccepted: Boolean,
    ) {
        // KMK <--
        val automatic = WORK_NAME_AUTO in tags
        val fetchDetails = !inputData.getBoolean(KEY_CHAPTERS_ONLY, false) && libraryPreferences.autoUpdateMetadata().get()
        val startedElapsed = SystemClock.elapsedRealtime()
        val prefStore = Injekt.get<PreferenceStore>()
        val maxConcurrentSources = TakimiUpdateAccelerator.getConcurrentSources(prefStore)
        val concurrencySetting = TakimiUpdateAccelerator.getSourceConcurrencySetting(prefStore)
        val perSourceConcurrency = TakimiUpdateAccelerator.baseSourceConcurrency(concurrencySetting)
        val sourceSlots = LibrarySourceSlots { if (it in mangaDexSourceIds) 1 else perSourceConcurrency }
        val adaptiveConcurrency = concurrencySetting == TakimiUpdateAccelerator.ADAPTIVE_SOURCE_CONCURRENCY
        val mangaTimeoutMillis = TakimiUpdateAccelerator.getMangaTimeoutMillis(prefStore)
        val cbEnabled = TakimiUpdateAccelerator.isCircuitBreakerEnabled(prefStore)
        val cbThreshold = TakimiUpdateAccelerator.getCircuitBreakerThreshold(prefStore)

        // Excluded sources must not inflate the progress denominator.
        mangaToUpdate = mangaToUpdate.filterNot {
            (it.manga.source in LIBRARY_UPDATE_EXCLUDED_SOURCES).also { excluded ->
                if (excluded) excludeFromQueue("excluded_source")
            }
        }
        lastProgressNotifAtMs.set(0L)
        lastShownCompletedCount = 0
        val semaphore = Semaphore(maxConcurrentSources)
        val remainingSources = MutableStateFlow(mangaToUpdate.map { it.manga.source }.distinct().size)
        // KMK --> A queue already reduced to one worker must not slow down the other healthy source.
        val throttledSources = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        // KMK <--
        val progressCount = AtomicInt(0)
        val currentlyUpdatingManga = CopyOnWriteArrayList<Manga>()
        // KMK --> Consumers read new chapters only after all writers have joined.
        val newUpdates = Collections.synchronizedList(mutableListOf<Pair<Manga, Array<Chapter>>>())
        val failedCount = AtomicInteger(0)
        // KMK <--
        val hasDownloads = AtomicBoolean(false)
        // KMK -->
        val attemptedCount = if (diagnosticConsent != null) AtomicInteger(0) else null
        // KMK <--
        val successfulCount = AtomicInteger(0)
        val deferredCount = AtomicInteger(0)
        val deferredReasons = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        val failureReasons = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        val authenticationReasons = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        // KMK --> Keep the breakdown beside anonymous timings. Source IDs never leave the worker.
        val failuresBySource = if (diagnosticConsent != null) {
            java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>>()
        } else {
            null
        }
        // KMK <--
        fun recordFailure(manga: Manga, reason: String, httpCode: Int? = null) {
            liveLibraryUpdate.recordFailure(manga.source, httpCode, timedOut = reason == "timeout")
            failureReasons.computeIfAbsent(reason) { AtomicInteger(0) }.incrementAndGet()
            // KMK -->
            failuresBySource?.computeIfAbsent(manga.source) { java.util.concurrent.ConcurrentHashMap() }
                ?.computeIfAbsent(reason) { AtomicInteger(0) }?.incrementAndGet()
            // KMK <--
        }
        suspend fun saveFailure(manga: Manga, message: String?, markRadarBroken: Boolean = manga.source != MERGED_SOURCE_ID) {
            // KMK -->
            failedCount.incrementAndGet()
            // KMK <--
            try {
                writeErrorToDB(manga to message, markRadarBroken = markRadarBroken)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.WARN) { "Unable to save chapter update error" }
            }
        }
        suspend fun recordLocalFailure(manga: Manga) {
            recordFailure(manga, "local_update")
            saveFailure(manga, "Ошибка локальной обработки глав", markRadarBroken = false)
        }
        val sourceTimings = java.util.concurrent.ConcurrentHashMap<Long, LibraryUpdateSummary.SourceTiming>()
        val sourceDeferrals = java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>>()
        fun recordDeferred(manga: Manga, reason: String) {
            markDeferred(manga.id)
            deferredCount.incrementAndGet()
            liveLibraryUpdate.recordDeferred(manga.source, reason)
            deferredReasons.computeIfAbsent(reason) { AtomicInteger(0) }.incrementAndGet()
            sourceDeferrals.computeIfAbsent(manga.source) { java.util.concurrent.ConcurrentHashMap() }
                .computeIfAbsent(reason) { AtomicInteger(0) }.incrementAndGet()
        }
        val skippedCount = AtomicInteger(0)
        // KMK -->
        val queue = mangaToUpdate.groupingBy { it.manga.source }.eachCount()
        liveLibraryUpdate.begin(
            queue = queue,
            // KMK <--
            automatic = automatic,
            librarySize = librarySize,
            selectedScopeSize = selectedScopeSize,
            selectionScope = selectionScope,
        )
        var summaryStatus = "failed"
        // SY -->
        val mdlistLogged = mdList.isLoggedIn
        // SY <--

        val fetchWindow = fetchInterval.getWindow(ZonedDateTime.now())

        // KMK --> Observe only a consented chapter queue, including cancellation and source failures.
        val powerObserver = if (diagnosticConsent != null) LibraryUpdatePower.start(context) else null
        val conditionsAtStart = powerObserver?.let { TakimiTimings.readConditions(context) }
        // KMK <--
        try {
            // Upgrade corroborated old frozen identities once per run rather
            // than rewriting the entire state file for each updated title.
            if (mangaToUpdate.isNotEmpty()) {
                try {
                    eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.repairLegacyFrozenRecordsBeforeUpdate()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Legacy frozen identity repair deferred" }
                }
            }
            coroutineScope {
                mangaToUpdate.groupBy { it.manga.source }
                    // SY -->
                    .filterNot { it.key in LIBRARY_UPDATE_EXCLUDED_SOURCES }
                    // SY <--
                    .values
                    // TakimiSU v2.4: LPT scheduling — крупные источники стартуют первыми, без одиночного хвоста в конце
                    .sortedWith(
                        compareByDescending<List<LibraryManga>> { batch ->
                            batch.any { it.manga.id in releasePriorityIds }
                        }.thenByDescending { it.size },
                    )
                    .map { mangaInSource ->
                        // KMK --> Acquire permits in the planned order before dispatching source work.
                        async(start = CoroutineStart.UNDISPATCHED) {
                            val queuedAt = SystemClock.elapsedRealtime()
                            semaphore.withPermit {
                                yield()
                                val sourceStarted = SystemClock.elapsedRealtime()
                                val sourceId = mangaInSource.first().manga.source
                                liveLibraryUpdate.startSource(sourceId)
                                if (
                                    mdlistLogged &&
                                    mangaInSource.firstOrNull()
                                        ?.let { it.manga.source in mangaDexSourceIds } == true
                                ) {
                                    launch {
                                        mangaInSource.forEach { (manga) ->
                                            try {
                                                val tracks = getTracks.await(manga.id)
                                                if (tracks.isEmpty() ||
                                                    tracks.none { it.trackerId == TrackerManager.MDLIST }
                                                ) {
                                                    val track = mdList.createInitialTracker(manga)
                                                    insertTrack.await(mdList.refresh(track).toDomainTrack(false)!!)
                                                }
                                            } catch (e: Exception) {
                                                if (e is CancellationException) throw e
                                                logcat(LogPriority.ERROR) { "Error adding initial track" }
                                            }
                                        }
                                    }
                                }

                                val effectiveConcurrency = if (
                                    sourceId in mangaDexSourceIds ||
                                    sourceId == MERGED_SOURCE_ID
                                ) {
                                    1
                                } else {
                                    perSourceConcurrency
                                }
                                val nextMangaIndex = AtomicInteger(0)
                                val throttleMutex = Mutex()
                                val consecutiveFailures = AtomicInteger(0)
                                val recoveredSuccesses = AtomicInteger(0)
                                val throttledTitles = AtomicInteger(0)
                                val allowTailWorker = adaptiveConcurrency && effectiveConcurrency == 2 && mangaInSource.size >= 3
                                // KMK -->
                                val largeQueue = effectiveConcurrency > 1 &&
                                    TakimiUpdateAccelerator.isLargeQueue(mangaInSource.size, mangaToUpdate.size)
                                val observeHealth = allowTailWorker || largeQueue
                                val healthyStreak = MutableStateFlow(0)
                                // KMK <--
                                val peakWorkerCount = AtomicInteger(effectiveConcurrency)
                                val phaseTimings = if (diagnosticConsent != null) LibrarySourcePhaseTimings() else null
                                // KMK --> A free slot can help the largest automatic queue before the last two sources.
                                // Keep background request spacing until the original priority policy allows a faster tail.
                                fun canAddTailWorker(): Boolean {
                                    val remaining = remainingSources.value
                                    return TakimiUpdateAccelerator.canAddTailWorker(
                                        remaining,
                                        healthyStreak.value,
                                        sourceId in throttledSources || SourceRateLimiter.hasActiveBackoff(sourceId),
                                        spareCapacityForLargeQueue = largeQueue && remaining < maxConcurrentSources,
                                    )
                                }
                                // KMK <--

                                coroutineScope {
                                    // Start with the configured base; an adaptive worker may join only the healthy tail.
                                    suspend fun consumeQueue(extra: Boolean) {
                                        while (true) {
                                            ensureActive()
                                            if (extra && !canAddTailWorker()) break
                                            val libraryManga = mangaInSource.getOrNull(nextMangaIndex.getAndIncrement())
                                                ?: break
                                            val manga = libraryManga.manga
                                            if (extra) peakWorkerCount.set(3)

                                            val processOne: suspend () -> Unit = executeOne@{
                                                ensureActive()
                                                // Only actual network cooldowns defer work; local failures reduce concurrency.
                                                val cooldownReason = SourceRateLimiter.activeCooldownReason(sourceId)
                                                if (cooldownReason != null) {
                                                    if (observeHealth) healthyStreak.value = 0
                                                    recordDeferred(manga, cooldownReason)
                                                    logcat { "Library update deferred by source protection" }
                                                    val done = progressCount.incrementAndFetch()
                                                    maybeShowProgressNotification(
                                                        updatingManga = currentlyUpdatingManga,
                                                        completedCount = done,
                                                        force = done >= mangaToUpdate.size,
                                                    )
                                                    return@executeOne
                                                }

                                                if (sourceId in throttledSources) throttledTitles.incrementAndGet()

                                                // Re-read after waiting; never fetch a stale queue identity.
                                                val liveManga = try {
                                                    getManga.awaitStrict(manga.id)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    recordLocalFailure(manga)
                                                    val done = progressCount.incrementAndFetch()
                                                    maybeShowProgressNotification(currentlyUpdatingManga, done, force = done >= mangaToUpdate.size)
                                                    return@executeOne
                                                }
                                                if (liveManga?.favorite != true ||
                                                    liveManga.source != manga.source || liveManga.url != manga.url ||
                                                    (automatic && liveManga.fetchInterval == -FetchInterval.MANUAL_DISABLE)
                                                ) {
                                                    clearDeferred(manga.id)
                                                    skippedCount.incrementAndGet()
                                                    liveLibraryUpdate.recordSkipped(sourceId)
                                                    val done = progressCount.incrementAndFetch()
                                                    maybeShowProgressNotification(
                                                        updatingManga = currentlyUpdatingManga,
                                                        completedCount = done,
                                                        force = done >= mangaToUpdate.size,
                                                    )
                                                    return@executeOne
                                                }

                                                withUpdateNotification(
                                                    currentlyUpdatingManga,
                                                    progressCount,
                                                    manga,
                                                ) {
                                                    var chaptersUpdated = false
                                                    try {
                                                        // KMK -->
                                                        val phase = if (extra) LibrarySourcePhaseTimings.Phase.ADAPTIVE_REFRESH else LibrarySourcePhaseTimings.Phase.TITLE_REFRESH
                                                        val fetched = phaseTimings.measurePhase(phase) {
                                                            attemptedCount?.incrementAndGet()
                                                            val priority = SourceRequestPriority.forLibraryUpdate(
                                                                automatic,
                                                                remainingSources.value,
                                                                sourceId in throttledSources,
                                                                largeQueueReady = largeQueue && canAddTailWorker(),
                                                                throttledPeer = throttledSources.isNotEmpty() && sourceId !in throttledSources,
                                                            )
                                                            updateManga(
                                                                liveManga,
                                                                fetchWindow,
                                                                mangaTimeoutMillis,
                                                                phaseTimings,
                                                                fetchDetails,
                                                                sourceSlots,
                                                                extra,
                                                                priority,
                                                            )
                                                        }
                                                        // KMK <--
                                                        chaptersUpdated = true
                                                        val newChapters = fetched.chapters.sortedByDescending { it.sourceOrder }

                                                        consecutiveFailures.set(0)
                                                        if (sourceId in throttledSources && recoveredSuccesses.incrementAndGet() >= 2) {
                                                            throttledSources.remove(sourceId)
                                                            recoveredSuccesses.set(0)
                                                        }

                                                        if (newChapters.isNotEmpty()) {
                                                            // TakimiSU v2.6.3 --> Reconcile Bridge & auto-restore BEFORE badge / auto-download / notifications
                                                            val bridgeReadIds = runCatching {
                                                                eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.onMangaChaptersUpdatedReturningBridgeReadIds(
                                                                    manga = manga,
                                                                    addedChaptersCount = newChapters.size,
                                                                )
                                                            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptySet())
                                                            runCatching {
                                                                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateManga(manga.id)
                                                            }
                                                            val effectiveNewChapters = if (bridgeReadIds.isEmpty()) {
                                                                newChapters
                                                            } else {
                                                                newChapters.map { ch -> if (ch.id in bridgeReadIds) ch.copy(read = true) else ch }
                                                            }
                                                            val unreadNewChapters = effectiveNewChapters.filter { !it.read }
                                                            val chaptersToDownload = if (unreadNewChapters.isNotEmpty()) {
                                                                filterChaptersForDownload.await(manga, unreadNewChapters)
                                                            } else {
                                                                emptyList()
                                                            }

                                                            if (chaptersToDownload.isNotEmpty()) {
                                                                downloadChapters(manga, chaptersToDownload)
                                                                hasDownloads.store(true)
                                                            }

                                                            val unreadAddedCount = unreadNewChapters.size
                                                            if (unreadAddedCount > 0 && !eu.kanade.tachiyomi.ui.updates.UpdatesTab.isCurrentlyVisible) {
                                                                updatesBadgeMutex.withLock {
                                                                    libraryPreferences.newUpdatesCount().getAndSet { (it + unreadAddedCount).coerceAtLeast(0) }
                                                                }
                                                            }

                                                            if (unreadNewChapters.isNotEmpty()) {
                                                                newUpdates.add(manga to unreadNewChapters.toTypedArray())
                                                            }
                                                        } else if (fetched.failure == null && eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit.isFrozen(manga.id)) {
                                                            try {
                                                                eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.retryFrozenRestoreAfterUpdate(manga)
                                                            } catch (e: CancellationException) {
                                                                throw e
                                                            } catch (_: Exception) {
                                                                logcat(LogPriority.WARN) { "Frozen shelf restoration deferred" }
                                                            }
                                                        }
                                                        fetched.failure?.let {
                                                            chaptersUpdated = false
                                                            throw it
                                                        }
                                                        // KMK -->
                                                        previousErrors?.get(manga.id)?.let { deleteLibraryUpdateErrors.afterRefresh(it) }
                                                        // KMK <--
                                                        SourceRadar.clearBrokenError(manga.id)
                                                        clearDeferred(manga.id)
                                                        if (sourceId != MERGED_SOURCE_ID) {
                                                            eu.kanade.tachiyomi.ui.manga.RadarSourceHealth.recordSuccess(sourceId)
                                                        }
                                                        successfulCount.incrementAndGet()
                                                        liveLibraryUpdate.recordSuccess(sourceId)
                                                        if (observeHealth) healthyStreak.update { it + 1 }
                                                    } catch (_: UpdateMangaFromRemote.StaleLibraryEntry) {
                                                        clearDeferred(manga.id)
                                                        skippedCount.incrementAndGet()
                                                        liveLibraryUpdate.recordSkipped(sourceId)
                                                    } catch (e: SourceRateLimiter.SourceCooldownException) {
                                                        if (observeHealth) healthyStreak.value = 0
                                                        recordDeferred(manga, e.reason)
                                                        logcat { "Library update deferred by cooldown" }
                                                    } catch (e: TimeoutCancellationException) {
                                                        if (observeHealth) healthyStreak.value = 0
                                                        ensureActive()
                                                        if (chaptersUpdated) {
                                                            consecutiveFailures.set(0)
                                                            recordLocalFailure(manga)
                                                            return@withUpdateNotification
                                                        }
                                                        recordFailure(manga, "timeout")
                                                        val errorMessage = "Таймаут запроса источника"
                                                        saveFailure(manga, errorMessage)
                                                        if (sourceId != MERGED_SOURCE_ID) {
                                                            eu.kanade.tachiyomi.ui.manga.RadarSourceHealth.recordFailure(
                                                                sourceId = sourceId,
                                                                sourceName = sourceManager.getOrStub(sourceId).name,
                                                                error = e,
                                                            )
                                                            recoveredSuccesses.set(0)
                                                            if (cbEnabled && consecutiveFailures.incrementAndGet() >= cbThreshold) {
                                                                throttledSources.add(sourceId)
                                                            }
                                                        }
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        ensureActive()
                                                        if (chaptersUpdated || e is LocalChapterUpdateException) {
                                                            consecutiveFailures.set(0)
                                                            recordLocalFailure(manga)
                                                            // A local database or post-processing error is not evidence
                                                            // of a broken source or an invalid title URL.
                                                            logcat(LogPriority.WARN) { "Local chapter processing failed" }
                                                            return@withUpdateNotification
                                                        }
                                                        val errorMessage = when (e) {
                                                            is NoChaptersException ->
                                                                context.stringResource(MR.strings.no_chapters_error)
                                                            is SourceNotInstalledException -> context.stringResource(
                                                                MR.strings.loader_not_implemented_error,
                                                            )

                                                            else -> e.message
                                                        }
                                                        val signal = SourceFailureSignal.from(e)
                                                        // KMK --> A missing or login-only title does not describe transport health.
                                                        val isRateOrCf = signal.rateLimited || signal.challenge
                                                        val isCbTrippable = TakimiUpdateAccelerator.isCircuitBreakerTrippableError(e, errorMessage)
                                                        if (observeHealth && (isRateOrCf || isCbTrippable || signal.deferred)) healthyStreak.value = 0
                                                        val failureKind = when {
                                                            e is NoChaptersException -> "empty_chapters"
                                                            e is SourceNotInstalledException -> "missing_source"
                                                            signal.authentication -> "authentication"
                                                            signal.httpCode != null -> "http_${signal.httpCode}"
                                                            else -> SourceFailureSignal.failureKind(e)
                                                        }
                                                        // KMK <--
                                                        // KMK --> Check connectivity only on transport errors. LAN sources can work without internet validation.
                                                        if (signal.httpCode == null && !isRateOrCf && !signal.deferred &&
                                                            failureKind in setOf("dns", "connection", "timeout") &&
                                                            !context.activeNetworkState().isConnected
                                                        ) {
                                                            recordDeferred(manga, "offline")
                                                            return@withUpdateNotification
                                                        }
                                                        // KMK <--
                                                        val isTemporaryRestriction = isRateOrCf || signal.deferred ||
                                                            (
                                                                signal.sourceWideAccessDenied &&
                                                                    SourceRateLimiter.remainingCooldownMillis(sourceId) > 0L
                                                                )
                                                        if (isTemporaryRestriction) {
                                                            recordDeferred(
                                                                manga,
                                                                when {
                                                                    signal.rateLimited -> "rate_limit"
                                                                    signal.challenge -> "challenge"
                                                                    signal.deferred -> "limiter_defer"
                                                                    signal.sourceWideAccessDenied -> "access_denied"
                                                                    else -> "other"
                                                                },
                                                            )
                                                            logcat { "Library update deferred by source restriction" }
                                                        } else {
                                                            signal.authenticationReason?.let { reason ->
                                                                authenticationReasons.computeIfAbsent(reason) { AtomicInteger(0) }.incrementAndGet()
                                                            }
                                                            // KMK -->
                                                            recordFailure(manga, failureKind, httpCode = signal.httpCode)
                                                            val message = signal.journalMessage(errorMessage) {
                                                                context.stringResource(KMR.strings.takimi_failure_login)
                                                            }
                                                            saveFailure(manga, message)
                                                            // KMK <--
                                                        }
                                                        recoveredSuccesses.set(0)
                                                        // The limiter already enforces explicit server cooldowns.
                                                        // Reduce concurrency for a challenge without a source-wide cooldown only.
                                                        if (cbEnabled && isRateOrCf && SourceRateLimiter.remainingCooldownMillis(sourceId) == 0L) {
                                                            throttledSources.add(sourceId)
                                                        }
                                                        if (sourceId != MERGED_SOURCE_ID) {
                                                            if (isRateOrCf || isCbTrippable) {
                                                                eu.kanade.tachiyomi.ui.manga.RadarSourceHealth.recordFailure(
                                                                    sourceId = sourceId,
                                                                    sourceName = sourceManager.getOrStub(sourceId).name,
                                                                    error = e,
                                                                )
                                                            }
                                                            // An explicit source cooldown already enforces backoff.
                                                            // Do not additionally latch the source off for the entire run
                                                            // because of the very same rate-limit/challenge signal.
                                                            val coveredByCooldown = isRateOrCf &&
                                                                SourceRateLimiter.remainingCooldownMillis(sourceId) > 0L
                                                            if (cbEnabled && isCbTrippable && !coveredByCooldown) {
                                                                if (consecutiveFailures.incrementAndGet() >= cbThreshold) {
                                                                    throttledSources.add(sourceId)
                                                                }
                                                            } else if (!isCbTrippable && !signal.deferred) {
                                                                // Non-transport failures break a consecutive transport-error streak.
                                                                consecutiveFailures.set(0)
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            val executeOne: suspend () -> Unit = {
                                                liveLibraryUpdate.startTitle(sourceId)
                                                // KMK --> Terminal outcomes count completion before notification work.
                                                try {
                                                    processOne()
                                                } finally {
                                                    liveLibraryUpdate.endTitle(sourceId)
                                                }
                                                // KMK <--
                                            }
                                            if (effectiveConcurrency <= 1 || sourceId in throttledSources) {
                                                throttleMutex.withLock { executeOne() }
                                            } else {
                                                executeOne()
                                            }
                                        }
                                    }
                                    // KMK --> Keep the slow active source in cancelled/failed reports too.
                                    var sourceCompleted = false
                                    try {
                                        runLibrarySourceWorkers(
                                            primaryCount = minOf(effectiveConcurrency, mangaInSource.size),
                                            allowTailWorker = allowTailWorker,
                                            remainingSources = remainingSources,
                                            healthyStreak = healthyStreak,
                                            tailEligible = ::canAddTailWorker,
                                            hasRemainingWork = { nextMangaIndex.get() < mangaInSource.size },
                                            consumeQueue = ::consumeQueue,
                                        )
                                        sourceCompleted = true
                                    } finally {
                                        throttledSources.remove(sourceId)
                                        // All child workers have unwound, including their active phase timers.
                                        // This is an in-memory snapshot; the outer summary still checks consent.
                                        if (diagnosticConsent != null) {
                                            sourceTimings[sourceId] = LibraryUpdateSummary.SourceTiming(
                                                queued = mangaInSource.size,
                                                waitMillis = (sourceStarted - queuedAt).coerceAtLeast(0L),
                                                elapsedMillis = (SystemClock.elapsedRealtime() - sourceStarted).coerceAtLeast(0L),
                                                throttledTitles = throttledTitles.get(),
                                                effectiveConcurrency = peakWorkerCount.get(),
                                                phases = phaseTimings?.snapshot().orEmpty(),
                                                completed = sourceCompleted,
                                                remoteLatency = phaseTimings?.remoteLatency(),
                                                fetchTiming = phaseTimings?.fetchTimings?.report(),
                                                remoteFailureDetails = phaseTimings?.failureDetails().orEmpty(),
                                                failureReasons = failuresBySource?.get(sourceId).orEmpty().mapValues { it.value.get() },
                                            )
                                        }
                                    }
                                    // KMK <--
                                }
                                liveLibraryUpdate.finishSource(sourceId)
                                remainingSources.update { it - 1 }
                            }
                        }
                    }
                    .awaitAll()
            }

            liveLibraryUpdate.finishChapterPhase()
            notifier.cancelProgressNotification()

            if (newUpdates.isNotEmpty()) {
                notifier.showUpdateNotifications(newUpdates)
                if (hasDownloads.load()) {
                    downloadManager.startDownloads()
                }
            }

            // KMK -->
            if (failedCount.get() > 0) notifier.showUpdateErrorNotification(failedCount.get())
            // KMK <--
            summaryStatus = "completed"
        } catch (e: CancellationException) {
            summaryStatus = "cancelled"
            throw e
        } finally {
            // KMK --> Freeze before sorting/saving the journal. An observer failure cannot fail the update.
            val power = runCatching { powerObserver?.stop() }.getOrNull()
            val powerReport = power?.report()?.copy(start = conditionsAtStart, end = TakimiTimings.readConditions(context))
            // KMK <--
            // Store only aggregate measurements, never title IDs, URLs or raw errors.
            runCatching {
                if (diagnosticConsent != null) {
                    val orderedTimings = sourceTimings.entries.sortedWith(
                        compareByDescending<Map.Entry<Long, LibraryUpdateSummary.SourceTiming>> { it.value.elapsedMillis }.thenBy { it.key },
                    )
                    LibraryUpdateSummary.save(
                        prefStore,
                        diagnosticConsent,
                        LibraryUpdateSummary(
                            elapsedMillis = (SystemClock.elapsedRealtime() - startedElapsed).coerceAtLeast(0L),
                            predictionMillis = predictionMillis,
                            selectionMillis = selectionMillis,
                            fetchDetails = fetchDetails,
                            // KMK -->
                            foregroundRequestAccepted = foregroundRequestAccepted,
                            power = powerReport,
                            // KMK <--
                            tail = liveLibraryUpdate.tailSnapshot(),
                            attempted = attemptedCount?.get(),
                            queued = mangaToUpdate.size,
                            librarySize = librarySize,
                            selectedScopeSize = selectedScopeSize,
                            selectionScope = selectionScope,
                            scopeExclusions = scopeExclusions.toMap(),
                            queueExclusions = queueExclusions.toMap(),
                            successful = successfulCount.get(),
                            deferred = deferredCount.get(),
                            skipped = skippedCount.get(),
                            failed = failedCount.get(),
                            newTitles = newUpdates.size,
                            newChapters = newUpdates.sumOf { it.second.size.toLong() },
                            status = summaryStatus,
                            automatic = automatic,
                            // KMK -->
                            sourceCount = queue.size,
                            // KMK <--
                            concurrentSources = maxConcurrentSources,
                            perSourceConcurrency = perSourceConcurrency,
                            adaptiveSourceConcurrency = adaptiveConcurrency,
                            titleTimeoutMillis = mangaTimeoutMillis.toLong(),
                            deferredReasons = deferredReasons.mapValues { it.value.get() },
                            failureReasons = failureReasons.mapValues { it.value.get() },
                            authenticationReasons = authenticationReasons.mapValues { it.value.get() },
                            versionCode = eu.kanade.tachiyomi.BuildConfig.VERSION_CODE,
                            circuitBreakerEnabled = cbEnabled,
                            circuitBreakerThreshold = cbThreshold,
                            // KMK -->
                            sourceTimings = orderedTimings.map { (id, timing) -> timing.copy(power = power?.source(id)) },
                            sourceDeferrals = queue
                                // KMK <--
                                .mapNotNull { (sourceId, queued) ->
                                    sourceDeferrals[sourceId]?.let { reasons ->
                                        LibraryUpdateSummary.SourceDeferral(queued, reasons.mapValues { it.value.get() })
                                    }
                                }.sortedWith(compareByDescending<LibraryUpdateSummary.SourceDeferral> { it.reasons.values.sum() }.thenByDescending { it.queued }),
                        ),
                        localSourceIds = orderedTimings.map { it.key },
                    )
                }
            }.onFailure {
                logcat(LogPriority.WARN) { "Unable to save local library update summary" }
            }
        }
    }

    private suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>) {
        // We don't want to start downloading while the library is updating, because websites
        // may don't like it and they could ban the user.
        // SY -->
        if (manga.source == MERGED_SOURCE_ID) {
            val downloadingManga = getMergedMangaForDownloading.await(manga.id)
                .associateBy { it.id }
            chapters.groupBy { it.mangaId }
                .forEach {
                    downloadManager.downloadChapters(
                        downloadingManga[it.key] ?: return@forEach,
                        it.value,
                        false,
                    )
                }

            return
        }
        // SY <--
        downloadManager.downloadChapters(manga, chapters, false)
    }

    /**
     * Updates the chapters for the given manga and adds them to the database.
     *
     * @param manga the manga to update.
     * @return the inserted chapters.
     */
    private suspend fun updateManga(
        manga: Manga,
        fetchWindow: Pair<Long, Long>,
        mangaTimeoutMillis: Long,
        phaseTimings: LibrarySourcePhaseTimings?,
        fetchDetails: Boolean,
        sourceSlots: LibrarySourceSlots,
        adaptiveTail: Boolean,
        priority: SourceRequestPriority,
    ): MergedSource.ReferenceUpdates {
        val source = sourceManager.getOrStub(manga.source)
        if (source is MergedSource) {
            if (fetchDetails) {
                try {
                    updateMangaFromRemote.refreshMergedLibraryDetails(source, manga)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw LocalChapterUpdateException(e)
                }
            }
            val result = source.syncReferences(manga) { reference ->
                val owner = try {
                    source.resolveChapterOwner(reference)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw LocalChapterUpdateException(e)
                }
                sourceSlots.withSlot(owner.source) {
                    refreshLibraryOwner(owner, !owner.initialized && fetchDetails, fetchWindow, mangaTimeoutMillis, phaseTimings).newChapters
                }
            }
            return if (getManga.awaitStrict(manga.id)?.favorite == true) result else result.copy(chapters = emptyList())
        }
        val update = sourceSlots.withSlot(manga.source, adaptiveTail) {
            refreshLibraryOwner(manga, fetchDetails, fetchWindow, mangaTimeoutMillis, phaseTimings, priority)
        }
        return MergedSource.ReferenceUpdates(if (update.manga.favorite) update.newChapters else emptyList())
    }

    private suspend fun refreshLibraryOwner(
        manga: Manga,
        fetchDetails: Boolean,
        fetchWindow: Pair<Long, Long>,
        mangaTimeoutMillis: Long,
        phaseTimings: LibrarySourcePhaseTimings?,
        priority: SourceRequestPriority = SourceRequestPriority.BACKGROUND,
    ): RemoteMangaUpdate {
        val source = sourceManager.getOrStub(manga.source)
        val permitStarted = phaseTimings?.start()
        return SourceRateLimiter.withPermitOrDefer(manga.source, priority) {
            if (permitStarted != null) phaseTimings?.finish(LibrarySourcePhaseTimings.Phase.LIMITER_WAIT, permitStarted)
            var remoteFailure: Exception? = null
            val result = updateMangaFromRemote.refreshLibraryChapters(
                source = source,
                manga = manga,
                fetchDetails = fetchDetails,
                fetchWindow = fetchWindow,
                timeoutMillis = mangaTimeoutMillis,
                onSourceFailure = { error ->
                    remoteFailure = error
                    SourceRateLimiter.onRequestFailure(manga.source, SourceFailureSignal.from(error))
                },
                onSourceSuccess = { SourceRateLimiter.onRequestSuccess(manga.source) },
                phaseTimings = phaseTimings,
                automatic = WORK_NAME_AUTO in tags,
            )
            val error = result.exceptionOrNull()
            if (error != null) {
                if (error is CancellationException || error is UpdateMangaFromRemote.StaleLibraryEntry) throw error
                if (error is Exception && error !== remoteFailure && error !is NoChaptersException &&
                    error !is SourceNotInstalledException
                ) {
                    throw LocalChapterUpdateException(error)
                }
                throw error
            }
            result.getOrThrow()
        }
    }

    // SY -->
    /**
     * filter all follows from Mangadex and only add reading or rereading manga to library
     */
    private suspend fun syncFollows() = coroutineScope {
        val preferences = Injekt.get<SourcePreferences>()
        var count = 0
        val mangaDex = MdUtil.getEnabledMangaDex(preferences, sourceManager = sourceManager)
            ?: return@coroutineScope
        val syncFollowStatusInts = preferences.mangadexSyncToLibraryIndexes().get().map { it.toInt() }

        val size: Int
        mangaDex.fetchAllFollows()
            .filter { (_, metadata) ->
                syncFollowStatusInts.contains(metadata.followStatus)
            }
            .also { size = it.size }
            .forEach { (networkManga, metadata) ->
                ensureActive()

                count++
                notifier.showProgressNotification(
                    listOf(Manga.create().copy(ogTitle = networkManga.title)),
                    count,
                    size,
                )

                var dbManga = getManga.await(networkManga.url, mangaDex.id)

                // KMK -->
                // The follows list already carries each entry's cover. UpdateMangaFromRemote doesn't fetch
                // details here, so it only writes back the local manga: the cover has to be put on it first.
                val remoteThumbnailUrl = networkManga.thumbnail_url?.takeIf { it.isNotEmpty() }

                // Only new entries and entries whose cover URL changes get their cover refreshed (cached cover
                // dropped + coverLastModified bumped). Otherwise every sync would re-download every cover.
                var refreshCover = false
                // KMK <--

                if (dbManga == null) {
                    dbManga = networkToLocalManga(
                        Manga.create().copy(
                            url = networkManga.url,
                            ogTitle = networkManga.title,
                            // KMK -->
                            ogThumbnailUrl = remoteThumbnailUrl,
                            // KMK <--
                            source = mangaDex.id,
                            favorite = true,
                            dateAdded = System.currentTimeMillis(),
                        ),
                    )
                    // KMK -->
                    refreshCover = true
                    // KMK <--
                } else if (!dbManga.favorite) {
                    updateManga.awaitUpdateFavorite(dbManga.id, true)
                }

                // KMK -->
                // Only fill a missing cover. An existing one comes from the details parser, which applies the
                // cover-quality and first-volume-cover preferences that the follows list doesn't.
                if (remoteThumbnailUrl != null && dbManga.ogThumbnailUrl.isNullOrBlank()) {
                    val shownThumbnailUrl = dbManga.thumbnailUrl
                    dbManga = dbManga.copy(ogThumbnailUrl = remoteThumbnailUrl)
                    // A custom thumbnail URL still wins over the filled one: its cached cover stays valid.
                    if (dbManga.thumbnailUrl != shownThumbnailUrl) refreshCover = true
                }
                // KMK <--

                updateMangaFromRemote(
                    manga = dbManga,
                    // KMK -->
                    // manualFetch makes UpdateMangaFromRemote refresh the cover even when its URL is unchanged,
                    // and makes SyncChaptersWithSource recalculate the fetch interval (only if it has chapters).
                    manualFetch = refreshCover,
                )
                    .onSuccess {
                        // Without manualFetch, still recalculate the fetch interval as manualFetch would.
                        if (!refreshCover) {
                            // Like UpdateMangaFromRemote, don't let one entry's failure stop the rest of the sync.
                            try {
                                // Not for an entry with no chapters (new follows, follows never updated): the
                                // interval would be a guess, and its nextUpdate could make the "outside release
                                // period" restriction skip it in the next library update, which fetches its
                                // chapters. Checked right before recalculating, with a query that throws on failure
                                // instead of returning an empty list.
                                if (chapterRepository.getChapterByMangaId(dbManga.id).isNotEmpty()) {
                                    updateManga.awaitUpdateFetchInterval(dbManga)
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                logcat(LogPriority.ERROR, e)
                            }
                        }
                    }
                // KMK <--

                metadata.mangaId = dbManga.id
                insertFlatMetadata.await(metadata)
            }

        notifier.cancelProgressNotification()
    }

    /**
     * Method that updates the all mangas which are not tracked as "reading" on mangadex
     */
    private suspend fun pushFavorites() = coroutineScope {
        var count = 0
        val listManga = getFavorites.await().filter { it.source in mangaDexSourceIds }

        // filter all follows from Mangadex and only add reading or rereading manga to library
        if (mdList.isLoggedIn) {
            listManga.forEach { manga ->
                ensureActive()

                count++
                notifier.showProgressNotification(listOf(manga), count, listManga.size)

                // Get this manga's trackers from the database
                val dbTracks = getTracks.await(manga.id)

                // find the mdlist entry if its unfollowed the follow it
                var tracker = dbTracks.firstOrNull { it.trackerId == TrackerManager.MDLIST }
                    ?: mdList.createInitialTracker(manga).toDomainTrack(idRequired = false)

                if (tracker?.status == FollowStatus.UNFOLLOWED.long) {
                    tracker = tracker.copy(
                        status = FollowStatus.READING.long,
                    )
                    val updatedTrack = mdList.update(tracker.toDbTrack())
                    insertTrack.await(updatedTrack.toDomainTrack(false)!!)
                }
            }
        }

        notifier.cancelProgressNotification()
    }
    // SY <--

    private suspend fun maybeShowProgressNotification(
        updatingManga: CopyOnWriteArrayList<Manga>,
        completedCount: Int,
        force: Boolean = false,
    ) {
        val total = mangaToUpdate.size.coerceAtLeast(1)
        progressNotifMutex.withLock {
            val now = SystemClock.elapsedRealtime()
            val prev = lastProgressNotifAtMs.get()
            if (force || now - prev >= 250L) {
                val visibleCount = maxOf(lastShownCompletedCount, completedCount.coerceAtMost(total))
                notifier.showProgressNotification(updatingManga.take(6), visibleCount, total)
                lastShownCompletedCount = visibleCount
                lastProgressNotifAtMs.set(now)
            }
        }
    }

    private suspend fun withUpdateNotification(
        updatingManga: CopyOnWriteArrayList<Manga>,
        completed: AtomicInt,
        manga: Manga,
        block: suspend () -> Unit,
    ) = coroutineScope {
        ensureActive()

        updatingManga.add(manga)
        try {
            val cur = completed.load()
            maybeShowProgressNotification(updatingManga, cur, force = cur == 0 && updatingManga.size == 1)
            block()
        } finally {
            updatingManga.remove(manga)
        }

        ensureActive()

        val done = completed.incrementAndFetch()
        maybeShowProgressNotification(updatingManga, done, force = done >= mangaToUpdate.size)
    }

    // KMK -->
    private suspend fun writeErrorToDB(error: Pair<Manga, String?>, markRadarBroken: Boolean = true) {
        val errorMessage = error.second ?: context.stringResource(MR.strings.unknown_error)
        val errorMessageId = insertLibraryUpdateErrorMessages.insert(
            libraryUpdateErrorMessage = LibraryUpdateErrorMessage(-1L, errorMessage),
        )

        insertLibraryUpdateErrors.upsert(
            LibraryUpdateError(id = -1L, mangaId = error.first.id, messageId = errorMessageId),
        )
        if (markRadarBroken) SourceRadar.markBrokenError(error.first.id, errorMessage)
    }
    // KMK <--

    /**
     * Defines what should be updated within a service execution.
     */
    enum class Target {
        CHAPTERS, // Manga chapters

        // SY -->
        SYNC_FOLLOWS, // MangaDex specific, pull mangadex manga in reading, rereading

        PUSH_FAVORITES, // MangaDex specific, push mangadex manga to mangadex
        // SY <--
    }

    companion object {
        private val workerMutex = Mutex()
        // Shared with radar scans: never run a library update and radar network scan together.
        private val radarNetworkGate = Mutex()
        private const val RADAR_QUIET_PERIOD_MS = 60_000L

        @Volatile
        private var lastLibraryUpdateFinishedElapsedMs: Long = -1L

        private fun radarWaitMillis(automatic: Boolean): Long {
            if (workerMutex.isLocked) return 250L
            val finished = lastLibraryUpdateFinishedElapsedMs
            if (!automatic || finished < 0L) return 0L
            return (RADAR_QUIET_PERIOD_MS - (SystemClock.elapsedRealtime() - finished)).coerceAtLeast(0L)
        }

        internal suspend fun <T> withRadarNetworkAccess(
            automatic: Boolean,
            block: suspend () -> T,
        ): T {
            while (true) {
                val wait = radarWaitMillis(automatic)
                if (wait > 0L) {
                    delay(wait.coerceAtMost(1_000L))
                    continue
                }
                radarNetworkGate.withLock {
                    // A worker may have arrived while this scan waited for the gate.
                    if (radarWaitMillis(automatic) == 0L) return block()
                }
            }
        }
        private const val TAG = "LibraryUpdate"
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"

        private const val ERROR_LOG_HELP_URL = "https://komikku-app.github.io/docs/guides/troubleshooting/"

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"

        /**
         * Key that defines what should be updated.
         */
        private const val KEY_TARGET = "target"
        private const val KEY_CHAPTERS_ONLY = "chapters_only"

        // SY -->
        /**
         * Key for group to update.
         */
        const val KEY_GROUP = "group"
        const val KEY_GROUP_EXTRA = "group_extra"
        // SY <--

        // KMK -->
        private val admissionMutex = Mutex()
        // KMK <--

        // KMK -->
        private val scheduleReconcileMutex = Mutex()

        suspend fun reconcilePeriodicTask(context: Context): Boolean = scheduleReconcileMutex.withLock {
            val scheduled = context.workManager.getWorkInfosForUniqueWork(WORK_NAME_AUTO).await()
                .firstOrNull { !it.state.isFinished }
            val preferences = Injekt.get<LibraryPreferences>()
            val interval = preferences.autoUpdateInterval().get()
            if (interval <= 0 && scheduled == null) return@withLock false
            // Reconcile interrupted settings writes without moving an unchanged periodic schedule.
            if (interval > 0 && scheduled != null &&
                scheduled.periodicityInfo?.repeatIntervalMillis == TimeUnit.HOURS.toMillis(interval.toLong()) &&
                scheduled.constraints == periodicConstraints(preferences.autoUpdateDeviceRestrictions().get())
            ) {
                return@withLock true
            }

            setupTask(context).result.await()
            isPeriodicUpdateScheduled(context)
        }

        private fun periodicConstraints(restrictions: Set<String>): Constraints {
            val networkType = if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                NetworkType.UNMETERED
            } else {
                NetworkType.CONNECTED
            }
            val networkRequest = NetworkRequest.Builder().apply {
                removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                if (DEVICE_ONLY_ON_WIFI in restrictions) {
                    addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                }
                if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                    addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }
                .build()
            return Constraints.Builder()
                // 'networkRequest' only applies to Android 9+, otherwise 'networkType' is used
                .setRequiredNetworkRequest(networkRequest, networkType)
                .setRequiresCharging(DEVICE_CHARGING in restrictions)
                .setRequiresBatteryNotLow(true)
                .build()
        }
        // KMK <--

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ): androidx.work.Operation {
            val preferences = Injekt.get<LibraryPreferences>()
            val interval = prefInterval ?: preferences.autoUpdateInterval().get()
            return if (interval > 0) {
                // KMK -->
                val constraints = periodicConstraints(preferences.autoUpdateDeviceRestrictions().get())
                // KMK <--
                val request = PeriodicWorkRequestBuilder<LibraryUpdateJob>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .setInitialDelay(interval.toLong(), TimeUnit.HOURS)
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                context.workManager.cancelUniqueWork(WORK_NAME_AUTO)
            }
        }

        // KMK -->
        suspend fun startNow(
            context: Context,
            category: Category? = null,
            target: Target = Target.CHAPTERS,
            // SY -->
            group: Int = LibraryGroup.BY_DEFAULT,
            groupExtra: String? = null,
            // SY <--
            // KMK -->
            mangaIds: List<Long>? = null,
            chaptersOnly: Boolean = false,
            // KMK <--
        ): Boolean = withIOContext {
            admissionMutex.withLock {
                val wm = context.workManager
                // KEEP also rejects pending chains, including their pre-update sync step.
                if (wm.getWorkInfosForUniqueWork(WORK_NAME_MANUAL).await().any { !it.state.isFinished } ||
                    wm.getWorkInfosByTag(TAG).await().any { it.state == WorkInfo.State.RUNNING }
                ) {
                    return@withLock false
                }

                val syncPreferences: SyncPreferences = Injekt.get()
                // KMK -->
                val syncSelection = SyncDataJob.selectionData(syncPreferences)
                // KMK <--
                val syncBeforeUpdate = syncPreferences.isSyncEnabled()
                if (syncBeforeUpdate && wm.getWorkInfosByTag(SyncDataJob.TAG_JOB).await().any { it.state == WorkInfo.State.RUNNING }) {
                    return@withLock false
                }

                val selections = LibraryUpdateSelectionStore(context.filesDir)
                // A stopped worker can restart with the same WorkSpec, so retain every unfinished request.
                // Only the next admission removes terminal requests and files orphaned before enqueue.
                for (requestId in selections.requests()) {
                    val work = wm.getWorkInfoById(requestId).await()
                    if (work == null || work.state.isFinished) selections.delete(requestId)
                }

                val requestId = UUID.randomUUID()
                val input = workDataOf(
                    KEY_CATEGORY to category?.id,
                    KEY_TARGET to target.name,
                    KEY_CHAPTERS_ONLY to chaptersOnly,
                    // SY -->
                    KEY_GROUP to group,
                    KEY_GROUP_EXTRA to groupExtra,
                    // SY <--
                )
                val inputData = Data.Builder().putAll(input).apply {
                    if (mangaIds != null) putString(LibraryUpdateSelectionStore.REQUEST_ID_KEY, requestId.toString())
                }.build()
                val libraryUpdateJob = OneTimeWorkRequestBuilder<LibraryUpdateJob>()
                    .setId(requestId)
                    .addTag(TAG)
                    .addTag(WORK_NAME_MANUAL)
                    .setInputData(inputData)
                    .build()

                currentCoroutineContext().ensureActive()
                val accepted = withContext(NonCancellable) {
                    // Finish the durable handoff before releasing the admission lock, even if its UI closes.
                    // This section schedules work only; the optional network sync runs in its own worker.
                    if (mangaIds != null) selections.write(requestId, mangaIds)
                    val operation = if (syncBeforeUpdate) {
                        val syncDataJob = OneTimeWorkRequestBuilder<SyncDataJob>()
                            // KMK -->
                            .setInputData(syncSelection)
                            // KMK <--
                            .addTag(SyncDataJob.TAG_JOB)
                            .addTag(SyncDataJob.TAG_MANUAL)
                            .addTag(SyncDataJob.TAG_BEFORE_LIBRARY_UPDATE)
                            .build()
                        wm.beginUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, syncDataJob)
                            .then(libraryUpdateJob)
                            .enqueue()
                    } else {
                        wm.enqueueUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, libraryUpdateJob)
                    }
                    operation.result.await()
                    val enqueued = wm.getWorkInfoById(requestId).await() != null
                    if (!enqueued && mangaIds != null) selections.delete(requestId)
                    enqueued
                }
                currentCoroutineContext().ensureActive()
                accepted
            }
        }
        // KMK <--

        private val stopScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun stop(context: Context) {
            val appContext = context.applicationContext
            stopScope.launch {
                try {
                    val wm = appContext.workManager
                    val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                        .addStates(listOf(WorkInfo.State.RUNNING))
                        .build()
                    val running = wm.getWorkInfos(workQuery).await()
                    // Cancel the whole pending manual chain, including a pre-update sync,
                    // otherwise the queued library worker can start immediately after Stop.
                    wm.cancelUniqueWork(WORK_NAME_MANUAL).result.await()
                    for (work in running.filter { WORK_NAME_AUTO in it.tags }) {
                        wm.cancelWorkById(work.id).result.await()
                    }
                    if (running.any { WORK_NAME_AUTO in it.tags }) {
                        reconcilePeriodicTask(appContext)
                    }
                    // The worker owns its status and notification cleanup in finally.
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                }
            }
        }

        // KMK -->
        /**
         * Returns true if a periodic job is currently scheduled.
         * @param context The application context.
         * @return True if a periodic job is scheduled, false otherwise.
         * @throws Exception If there is an error retrieving the work info.
         */
        suspend fun isPeriodicUpdateScheduled(context: Context): Boolean {
            return WorkerUtil.isPeriodicJobScheduled(context, WORK_NAME_AUTO)
        }
        // KMK <--
    }
}
