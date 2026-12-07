package mihon.domain.migration.usecases

import kotlin.math.abs
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import java.time.Instant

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
    ) {
        if (current.id == target.id) return
        val targetSource = sourceManager.get(target.source) ?: return
        val currentSource = sourceManager.get(current.source)
        val flags = /* KMK --> */ presetFlags ?: /* KMK <-- */ sourcePreferences.migrationFlags().get()

        try {
            updateMangaFromRemote(
                manga = target,
                fetchChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                val prevMangaChapters = getChaptersByMangaId.await(current.id, applyFilter = false)
                val mangaChapters = getChaptersByMangaId.await(target.id, applyFilter = false)

                val bridgeLink = eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
                    .getLinkForPrimary(current.id)
                val maxChapterRead = prevMangaChapters
                    .filter { it.read && it.isRecognizedNumber }
                    .maxOfOrNull { it.chapterNumber }

                // SY -->
                val historyUpdates = mutableListOf<HistoryUpdate>()
                val targetHistoryByChapter = getHistory.await(target.id).associateBy { it.chapterId }
                val prevHistoryList = getHistory.await(current.id)
                    // SY <--
                    // KMK -->
                    .associateBy { it.chapterId }
                // KMK <--

                val updatedMangaChapters = mangaChapters.map { mangaChapter ->
                    var updatedChapter = mangaChapter
                    if (updatedChapter.isRecognizedNumber) {
                        val prevMatches = prevMangaChapters
                            .filter { it.isRecognizedNumber && abs(it.chapterNumber - updatedChapter.chapterNumber) < 0.001 }

                        if (prevMatches.isNotEmpty()) {
                            val anyRead = prevMatches.any { it.read }
                            val anyBookmark = prevMatches.any { it.bookmark }
                            val bestPrev = prevMatches.firstOrNull { it.read }
                                ?: prevMatches.maxByOrNull { it.lastPageRead }
                                ?: prevMatches.first()
                            val readViaBridge = bridgeLink?.isChapterReadViaBridge(updatedChapter.chapterNumber) == true
                            updatedChapter = updatedChapter.copy(
                                // SY -->
                                // If chapters match then mark new manga's chapters read/unread as old one
                                read = mangaChapter.read || anyRead || readViaBridge,
                                // SY <--
                                dateFetch = bestPrev.dateFetch,
                                bookmark = mangaChapter.bookmark || anyBookmark,
                                lastPageRead = maxOf(mangaChapter.lastPageRead, prevMatches.maxOf { it.lastPageRead }),
                            )
                            // SY -->
                            // KMK -->
                            val bestHist = prevMatches
                                .mapNotNull { prevHistoryList[it.id] }
                                .filter { it.readAt != null }
                                .maxByOrNull { it.readAt!! }
                            bestHist?.takeIf { targetHistoryByChapter[mangaChapter.id]?.readAt == null }?.let { prevHistory ->
                                // KMK <--
                                historyUpdates += HistoryUpdate(
                                    mangaChapter.id,
                                    prevHistory.readAt ?: return@let,
                                    prevHistory.readDuration,
                                )
                            }
                            // SY <--
                        }
                        // KMK -->
                        // If chapters which only present on new manga then mark read up to latest read chapter number
                        else /* KMK <-- */ if (
                            (maxChapterRead != null && updatedChapter.chapterNumber <= maxChapterRead) ||
                            bridgeLink?.isChapterReadViaBridge(updatedChapter.chapterNumber) == true
                        ) {
                            updatedChapter = updatedChapter.copy(read = true)
                        }
                    }

                    updatedChapter
                }

                val chapterUpdates = updatedMangaChapters.map { it.toChapterUpdate() }
                updateChapter.awaitAll(chapterUpdates)
                val persisted = getChaptersByMangaId.await(target.id, applyFilter = false).associateBy { it.id }
                check(updatedMangaChapters.all { expected ->
                    val actual = persisted[expected.id]
                    actual != null && (!expected.read || actual.read) &&
                        (!expected.bookmark || actual.bookmark) && actual.lastPageRead >= expected.lastPageRead
                }) { "Migration chapter progress was not saved" }
                // SY -->
                upsertHistory.awaitAll(historyUpdates)
                // SY <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                setMangaCategories.await(target.id, categoryIds)
            }

            // Update track
            // SY -->
            if (MigrationFlag.TRACK in flags) {
                // SY <--
                getTracks.await(current.id).mapNotNull { track ->
                    val updatedTrack = track.copy(mangaId = target.id)

                    val service = enhancedServices
                        .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }

                    if (service != null) {
                        service.migrateTrack(updatedTrack, target, targetSource)
                    } else {
                        updatedTrack
                    }
                }
                    .takeIf { it.isNotEmpty() }
                    ?.let { insertTrack.awaitAll(it) }
            }

            // Delete downloaded
            if (MigrationFlag.REMOVE_DOWNLOAD in flags && currentSource != null) {
                downloadManager.deleteManga(current, currentSource)
            }

            // Update custom cover (recheck if custom cover exists)
            if (MigrationFlag.CUSTOM_COVER in flags && current.hasCustomCover()) {
                coverCache.setCustomCoverToCache(target, coverCache.getCustomCoverFile(current.id).inputStream())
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
                dateAdded = if (replace) current.dateAdded else Instant.now().toEpochMilli(),
                notes = if (MigrationFlag.NOTES in flags) current.notes else null,
            )

            updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))
            // TakimiSU -->
            runCatching {
                eu.kanade.tachiyomi.ui.manga.MangaNotesStore.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore.migrateMangaId(current.id, target.id, replace)
                val targetChaptersForBm = getChaptersByMangaId.await(target.id, applyFilter = false)
                eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore.migrateMangaIdWithChapters(current.id, target.id, targetChaptersForBm, replace)
                eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.library.TakimiMarathonStore.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine.migrateMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.migratePrimaryMangaId(current.id, target.id, replace)
                eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator.reconcileBridgeForPrimary(target.id)
                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateManga(target.id)
                eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateCache()
                eu.kanade.tachiyomi.ui.manga.SourceRadar.clearCacheForManga(target.id)
                if (replace) {
                    eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor.invalidateManga(current.id)
                    eu.kanade.tachiyomi.ui.manga.SourceRadar.clearCacheForManga(current.id)
                    eu.kanade.tachiyomi.ui.manga.SourceRadar.clearBrokenError(current.id)
                }
            }.onFailure { if (it is CancellationException) throw it }
            // TakimiSU <--
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
        }
    }
}
