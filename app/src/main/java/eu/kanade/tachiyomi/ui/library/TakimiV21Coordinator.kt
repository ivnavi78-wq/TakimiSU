package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.util.system.toast
import okio.buffer
import okio.source
import mihon.domain.source.interactor.UpdateMangaFromRemote
import eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import android.content.Context
import android.os.BatteryManager
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.SmartAheadChapterItem
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.manga.BridgeChapterCandidate
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class DuplicateDisplayItem(
    val pair: DuplicateMangaPair,
    val firstSourceName: String,
    val secondSourceName: String,
)

object TakimiV21Coordinator {

    fun mapMangaStatus(status: Long): CategoryRuleStatusFilter {
        return when (status.toInt()) {
            SManga.ONGOING -> CategoryRuleStatusFilter.ONGOING
            SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> CategoryRuleStatusFilter.COMPLETED
            SManga.ON_HIATUS -> CategoryRuleStatusFilter.HIATUS
            else -> CategoryRuleStatusFilter.ANY
        }
    }

    fun evaluateSilentAddCategories(
        manga: Manga,
        validCategories: List<Category>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): List<Long>? {
        if (!preferenceStore.getBoolean(TakimiCategoryRuleEngine.SILENT_ADD_ENABLED_PREF_KEY, true).get()) {
            return null
        }
        val validIds = validCategories.map { it.id }.filter { it > 0L }.toSet()
        if (validIds.isEmpty()) return null

        val sourceName = Injekt.get<SourceManager>().get(manga.source)?.name.orEmpty()
        val candidate = CategoryMangaCandidate(
            mangaId = manga.id,
            sourceId = manga.source,
            sourceName = sourceName,
            title = manga.title,
            genres = manga.genre.orEmpty(),
            status = mapMangaStatus(manga.status),
            rating = TakimiMetadataStore.getRating(manga.id),
            isPinned = TakimiMetadataStore.isPinned(manga.id),
            currentCategoryIds = emptyList(),
        )
        val decision = TakimiCategoryRuleEngine.evaluateOnAdd(candidate, validIds)
        return if (decision.matchedCategoryIds.isNotEmpty()) decision.targetCategoryIds else null
    }

    suspend fun setCategoriesForManga(mangaId: Long, categoryIds: List<Long>) {
        Injekt.get<SetMangaCategories>().await(mangaId, categoryIds)
    }

    fun onManualCategoryChange(
        mangaId: Long,
        newCategoryIds: List<Long>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        TakimiCategoryRuleEngine.markManuallyCategorized(mangaId)
        val frozenCatId = preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).get()
        if (TakimiLibraryAudit.isFrozen(mangaId) && (frozenCatId <= 0L || frozenCatId !in newCategoryIds)) {
            TakimiLibraryAudit.markManuallyUnfrozen(mangaId)
        }
    }

    suspend fun collectLibraryTagsWithCounts(): List<Pair<String, Int>> {
        val library = runCatching { Injekt.get<GetLibraryManga>().await() }
            .getOrDefault(emptyList())
            .distinctBy { it.manga.id }
        val counts = LinkedHashMap<String, Int>()
        val canonical = HashMap<String, String>()
        library.forEach { lib ->
            lib.manga.genre.orEmpty().forEach { raw ->
                val clean = raw.trim()
                if (clean.isEmpty()) return@forEach
                val key = clean.lowercase()
                val label = canonical.getOrPut(key) { clean }
                counts[label] = (counts[label] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key to it.value }
    }

    suspend fun runBulkCategorySort(respectManualLocks: Boolean = true): Pair<Int, Int> {
        val getCategories = Injekt.get<GetCategories>()
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val setMangaCategories = Injekt.get<SetMangaCategories>()
        val sourceManager = Injekt.get<SourceManager>()

        val validIds = getCategories.await()
            .filterNot(Category::isSystemCategory)
            .map { it.id }
            .toSet()
        if (validIds.isEmpty()) return 0 to 0

        val library = getLibraryManga.await().distinctBy { it.manga.id }
        val candidates = library.map { lib ->
            val m = lib.manga
            CategoryMangaCandidate(
                mangaId = m.id,
                sourceId = m.source,
                sourceName = sourceManager.get(m.source)?.name.orEmpty(),
                title = m.title,
                genres = m.genre.orEmpty(),
                status = mapMangaStatus(m.status),
                rating = TakimiMetadataStore.getRating(m.id),
                isPinned = TakimiMetadataStore.isPinned(m.id),
                currentCategoryIds = lib.categories.filter { it > 0L },
            )
        }

        val frozenIds = TakimiLibraryAudit.frozenByMangaId.value.keys
        val plans = TakimiCategoryRuleEngine.planBulkSort(
            library = candidates,
            validCategoryIds = validIds,
            frozenMangaIds = frozenIds,
            respectManualLocks = respectManualLocks,
        )

        var moved = 0
        for (plan in plans) {
            setMangaCategories.await(plan.mangaId, plan.targetCategoryIds)
            moved++
        }
        return moved to library.size
    }

    suspend fun ensureFrozenCategoryId(
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Long {
        val getCategories = Injekt.get<GetCategories>()
        val existing = getCategories.await().filterNot(Category::isSystemCategory)
        val savedId = preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).get()
        if (savedId > 0L && existing.any { it.id == savedId }) {
            ensureCategoryInUpdateWhitelist(savedId)
            return savedId
        }
        val byName = existing.firstOrNull {
            it.name.equals(TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME, ignoreCase = true)
        }
        if (byName != null) {
            preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).set(byName.id)
            ensureCategoryInUpdateWhitelist(byName.id)
            return byName.id
        }

        val createCat = Injekt.get<CreateCategoryWithName>()
        createCat.await(TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME)
        val created = getCategories.await()
            .filterNot(Category::isSystemCategory)
            .firstOrNull { it.name == TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME }
            ?: return -1L

        preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).set(created.id)
        ensureCategoryInUpdateWhitelist(created.id)
        return created.id
    }

    private fun ensureCategoryInUpdateWhitelist(categoryId: Long) {
        if (categoryId <= 0L) return
        val libPrefs = Injekt.get<LibraryPreferences>()
        val includedPref = libPrefs.updateCategories()
        val current = includedPref.get()
        if (current.isNotEmpty() && categoryId.toString() !in current) {
            includedPref.set(current + categoryId.toString())
        }
    }

    suspend fun runAutoFreezeAudit(
        force: Boolean = false,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Pair<Int, Int> {
        val enabled = preferenceStore.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false).get()
        if (!force && !enabled) return 0 to 0

        val staleDays = preferenceStore.getInt(TakimiLibraryAudit.STALE_DAYS_PREF_KEY, 90).get()
        val skipPinned = preferenceStore.getBoolean(TakimiLibraryAudit.SKIP_PINNED_PREF_KEY, true).get()
        val frozenCatId = ensureFrozenCategoryId(preferenceStore)
        if (frozenCatId <= 0L) return 0 to 0

        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val setMangaCategories = Injekt.get<SetMangaCategories>()

        val library = getLibraryManga.await().distinctBy { it.manga.id }
        val snapshots = library.map { lib ->
            val m = lib.manga
            val chapters = runCatching { getChapters.await(m.id, applyFilter = false) }.getOrDefault(emptyList())
            val maxNum = chapters.maxOfOrNull { it.chapterNumber } ?: -1.0
            val maxTs = chapters.maxOfOrNull { maxOf(it.dateUpload, it.dateFetch) } ?: 0L
            AuditMangaSnapshot(
                mangaId = m.id,
                sourceId = m.source,
                title = m.title,
                isOngoing = m.status.toInt() == SManga.ONGOING,
                isPinned = TakimiMetadataStore.isPinned(m.id),
                categoryIds = lib.categories.filter { it > 0L },
                latestChapterNumber = maxNum,
                latestChapterTimestamp = maxTs,
                unreadCount = lib.unreadCount.toInt(),
            )
        }

        val snapshotById = snapshots.associateBy { it.mangaId }
        val plans = TakimiLibraryAudit.planAutoFreeze(
            library = snapshots,
            frozenCategoryId = frozenCatId,
            staleDays = staleDays,
            skipPinned = skipPinned,
        )

        var frozenCount = 0
        for (plan in plans) {
            val snap = snapshotById[plan.mangaId] ?: continue
            setMangaCategories.await(plan.mangaId, plan.targetCategoryIds)
            TakimiLibraryAudit.commitFrozen(snap, frozenCatId)
            frozenCount++
        }
        return frozenCount to library.size
    }

    suspend fun onMangaChaptersUpdated(manga: Manga, addedChaptersCount: Int) {
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val chapters = runCatching { getChapters.await(manga.id, applyFilter = false) }.getOrDefault(emptyList())

        if (TakimiLibraryAudit.isFrozen(manga.id)) {
            val validCatIds = Injekt.get<GetCategories>().await()
                .filterNot(Category::isSystemCategory)
                .map { it.id }
                .toSet()
            val maxNum = chapters.maxOfOrNull { it.chapterNumber } ?: -1.0
            val maxTs = chapters.maxOfOrNull { maxOf(it.dateUpload, it.dateFetch) } ?: 0L
            val plan = TakimiLibraryAudit.evaluateAutoRestoreOnUpdate(
                mangaId = manga.id,
                addedChaptersCount = addedChaptersCount,
                latestChapterNumber = maxNum,
                latestChapterTimestamp = maxTs,
                existingValidCategoryIds = validCatIds,
            )
            if (plan != null) {
                Injekt.get<SetMangaCategories>().await(manga.id, plan.restoreCategoryIds)
                TakimiLibraryAudit.commitRestored(manga.id)
            }
        }

        reconcileBridgeForPrimary(manga.id, chapters)
    }

    suspend fun reconcileBridgeForPrimary(
        primaryMangaId: Long,
        preloadedChapters: List<tachiyomi.domain.chapter.model.Chapter>? = null,
    ): Int {
        if (TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) == null) return 0
        val chapters = preloadedChapters ?: runCatching {
            Injekt.get<GetChaptersByMangaId>().await(primaryMangaId, applyFilter = false)
        }.getOrDefault(emptyList())
        if (chapters.isEmpty()) return 0

        val candidates = chapters.map { ch ->
            BridgeChapterCandidate(
                chapterId = ch.id,
                chapterNumber = ch.chapterNumber,
                isRead = ch.read,
            )
        }
        val res = TakimiChapterBridgeStore.reconcilePrimaryChapters(primaryMangaId, candidates)
        if (res.chapterIdsToMarkRead.isNotEmpty()) {
            val updates = res.chapterIdsToMarkRead.map { ChapterUpdate(id = it, read = true) }
            runCatching { Injekt.get<UpdateChapter>().awaitAll(updates) }
        }
        return res.chapterIdsToMarkRead.size
    }

    suspend fun findLibraryDuplicates(): List<DuplicateDisplayItem> {
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val sourceManager = Injekt.get<SourceManager>()
        val coverCache = Injekt.get<CoverCache>()
        val library = getLibraryManga.await().distinctBy { it.manga.id }
        val snapshots = library.map { lib ->
            val m = lib.manga
            val altTitles = buildList {
                if (m.ogTitle.isNotBlank() && m.ogTitle != m.title) add(m.ogTitle)
                addAll(SourceRadar.extractAltTitlesPublic(m.description))
            }.distinct()
            val coverHash = runCatching {
                val file = coverCache.getCoverFile(m.thumbnailUrl)
                if (file != null && file.exists() && file.length() > 0L) {
                    file.source().buffer().use { TakimiBannerFilterStore.computeDHash(it) }
                } else {
                    null
                }
            }.getOrNull()
            AuditMangaSnapshot(
                mangaId = m.id,
                sourceId = m.source,
                title = m.title,
                isOngoing = m.status.toInt() == SManga.ONGOING,
                isPinned = TakimiMetadataStore.isPinned(m.id),
                categoryIds = lib.categories.filter { it > 0L },
                latestChapterNumber = -1.0,
                latestChapterTimestamp = 0L,
                unreadCount = lib.unreadCount.toInt(),
                altTitles = altTitles,
                coverDHash = coverHash,
            )
        }
        return TakimiLibraryAudit.findPotentialDuplicates(snapshots).map { pair ->
            DuplicateDisplayItem(
                pair = pair,
                firstSourceName = sourceManager.get(pair.firstSourceId)?.name ?: "ID ${pair.firstSourceId}",
                secondSourceName = sourceManager.get(pair.secondSourceId)?.name ?: "ID ${pair.secondSourceId}",
            )
        }
    }

    suspend fun runSmartAheadDownloads(
        context: Context,
        ignoreConstraints: Boolean = false,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Pair<Int, Int> {
        val enabled = preferenceStore.getBoolean(SmartAheadDownloadPlanner.ENABLED_PREF_KEY, false).get()
        if (!ignoreConstraints && !enabled) return 0 to 0

        val wifiOnly = preferenceStore.getBoolean(SmartAheadDownloadPlanner.WIFI_ONLY_PREF_KEY, true).get()
        val minBattery = preferenceStore.getInt(SmartAheadDownloadPlanner.MIN_BATTERY_PREF_KEY, 30).get()
        val aheadCount = preferenceStore.getInt(SmartAheadDownloadPlanner.AHEAD_COUNT_PREF_KEY, 2).get()
        val activeDays = preferenceStore.getInt(SmartAheadDownloadPlanner.ACTIVE_WINDOW_DAYS_PREF_KEY, 5).get()
        val cleanupRead = preferenceStore.getBoolean(SmartAheadDownloadPlanner.CLEANUP_READ_PREF_KEY, true).get()

        if (!ignoreConstraints) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val batteryPct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
            val onWifi = runCatching { context.isConnectedToWifi() }.getOrDefault(false)
            if (!SmartAheadDownloadPlanner.canRunNow(onWifi, batteryPct, wifiOnly, minBattery)) {
                return 0 to 0
            }
        }

        val activeIds = SmartAheadDownloadPlanner.getActiveMangaIds(activeDays)
        if (activeIds.isEmpty()) return 0 to 0

        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val downloadManager = Injekt.get<DownloadManager>()
        val sourceManager = Injekt.get<SourceManager>()

        val library = getLibraryManga.await()
            .distinctBy { it.manga.id }
            .filter { it.manga.id in activeIds && !it.manga.isLocal() }

        var queuedCount = 0
        var deletedCount = 0

        for (lib in library) {
            val manga = lib.manga
            val source = sourceManager.get(manga.source) ?: continue
            val chapters = runCatching { getChapters.await(manga.id, applyFilter = false) }
                .getOrDefault(emptyList())
                .sortedWith(compareBy<tachiyomi.domain.chapter.model.Chapter> { it.chapterNumber }.thenBy { it.sourceOrder })
            if (chapters.isEmpty()) continue

            val byId = chapters.associateBy { it.id }
            val items = chapters.map { ch ->
                SmartAheadChapterItem(
                    chapterId = ch.id,
                    chapterNumber = ch.chapterNumber,
                    isRead = ch.read,
                    isDownloaded = downloadManager.isChapterDownloaded(
                        chapterName = ch.name,
                        chapterScanlator = ch.scanlator,
                        chapterUrl = ch.url,
                        mangaTitle = manga.ogTitle,
                        sourceId = manga.source,
                    ),
                )
            }

            val plan = SmartAheadDownloadPlanner.buildPlanForManga(
                orderedChapters = items,
                aheadCount = aheadCount,
                cleanupRead = cleanupRead,
            )

            if (plan.chapterIdsToDelete.isNotEmpty()) {
                val toDel = plan.chapterIdsToDelete.mapNotNull { byId[it] }
                if (toDel.isNotEmpty()) {
                    downloadManager.deleteChapters(toDel, manga, source, ignoreCategoryExclusion = false)
                    SmartAheadDownloadPlanner.unmarkAutoDownloaded(toDel.map { it.id })
                    deletedCount += toDel.size
                }
            }

            if (plan.chapterIdsToDownload.isNotEmpty()) {
                val toDl = plan.chapterIdsToDownload.mapNotNull { byId[it] }
                if (toDl.isNotEmpty()) {
                    downloadManager.downloadChapters(manga, toDl, true)
                    SmartAheadDownloadPlanner.markAutoDownloaded(toDl.map { it.id })
                    queuedCount += toDl.size
                }
            }
        }

        return queuedCount to deletedCount
    }

    suspend fun applyAutoRulesAfterDetailsLoaded(
        manga: Manga,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Boolean {
        if (!manga.favorite) return false
        if (manga.genre.isNullOrEmpty()) return false
        if (!preferenceStore.getBoolean(TakimiCategoryRuleEngine.SILENT_ADD_ENABLED_PREF_KEY, true).get()) {
            return false
        }
        if (manga.id in TakimiCategoryRuleEngine.manualLockedIds.value) return false
        if (TakimiLibraryAudit.isFrozen(manga.id)) return false

        val getCategories = Injekt.get<GetCategories>()
        val currentCats = runCatching { getCategories.await(manga.id) }
            .getOrDefault(emptyList())
            .filterNot(Category::isSystemCategory)
        if (currentCats.isNotEmpty()) return false

        val allCategories = runCatching { getCategories.await() }
            .getOrDefault(emptyList())
            .filterNot(Category::isSystemCategory)
        val autoCatIds = evaluateSilentAddCategories(manga, allCategories, preferenceStore) ?: return false
        if (autoCatIds.isEmpty()) return false

        Injekt.get<SetMangaCategories>().await(manga.id, autoCatIds)
        return true
    }

    suspend fun openBridgeNextChapter(
        context: Context,
        primaryMangaId: Long,
        bridgeSourceId: Long,
        bridgeUrl: String,
        bridgeTitle: String,
        bridgeThumbnailUrl: String?,
        bridgeSourceName: String,
        afterChapterNumber: Double,
    ): Boolean {
        if (bridgeUrl.isBlank()) return false
        val donorManga = withIOContext {
            runCatching {
                Injekt.get<NetworkToLocalManga>().invoke(
                    manga = Manga.create().copy(
                        source = bridgeSourceId,
                        url = bridgeUrl,
                        ogTitle = bridgeTitle,
                        ogThumbnailUrl = bridgeThumbnailUrl,
                    ),
                    updateInfo = false,
                )
            }.getOrNull()
        } ?: return false

        if (primaryMangaId > 0L) {
            TakimiChapterBridgeStore.registerBridge(
                primaryMangaId = primaryMangaId,
                bridgeMangaId = donorManga.id,
                bridgeSourceId = bridgeSourceId,
                bridgeSourceName = bridgeSourceName,
                bridgeUrl = bridgeUrl,
                initialReadChapter = afterChapterNumber,
            )
        }

        val link = ChapterBridgeLink(
            primaryMangaId = primaryMangaId,
            bridgeMangaId = donorManga.id,
            bridgeSourceId = bridgeSourceId,
            bridgeSourceName = bridgeSourceName,
            bridgeUrl = bridgeUrl,
            maxBridgedChapter = afterChapterNumber,
        )
        return openNextChapterViaBridgeLink(context, link)
    }

    suspend fun openNextChapterViaBridgeLink(
        context: Context,
        link: ChapterBridgeLink,
    ): Boolean {
        val targetChapter = withIOContext {
            val getManga = Injekt.get<GetManga>()
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val sourceManager = Injekt.get<SourceManager>()
            val updateFromRemote = Injekt.get<UpdateMangaFromRemote>()

            val donor = getManga.await(link.bridgeMangaId) ?: return@withIOContext null
            var chapters = runCatching { getChapters.await(donor.id, applyFilter = false) }.getOrDefault(emptyList())

            val hasCandidate = chapters.any { it.chapterNumber > link.maxBridgedChapter + 0.001 && !it.read }
            if (!hasCandidate) {
                val source = sourceManager.get(donor.source)
                if (source != null) {
                    val fetchRes = runCatching {
                        updateFromRemote(
                            source = source,
                            manga = donor,
                            fetchDetails = false,
                            fetchChapters = true,
                            manualFetch = true,
                        ).getOrThrow()
                    }
                    chapters = runCatching { getChapters.await(donor.id, applyFilter = false) }.getOrDefault(emptyList())
                    if (fetchRes.isFailure && chapters.none { it.chapterNumber > link.maxBridgedChapter + 0.001 }) {
                        val errMsg = fetchRes.exceptionOrNull()?.message?.take(60) ?: "ошибка"
                        withUIContext {
                            context.toast("Донор Моста (${link.bridgeSourceName}) недоступен: $errMsg")
                        }
                    }
                }
            }

            chapters
                .filter { it.chapterNumber > link.maxBridgedChapter + 0.001 && !it.read }
                .minByOrNull { it.chapterNumber }
                ?: chapters
                    .filter { it.chapterNumber > link.maxBridgedChapter + 0.001 }
                    .minByOrNull { it.chapterNumber }
        } ?: return false

        withUIContext {
            context.startActivity(ReaderActivity.newIntent(context, link.bridgeMangaId, targetChapter.id))
        }
        return true
    }
}
