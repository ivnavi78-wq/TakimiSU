package eu.kanade.tachiyomi.ui.library

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.BatteryManager
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.SmartAheadChapterItem
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.RadarChapterPolicy
import eu.kanade.tachiyomi.ui.manga.RadarErrorCategory
import eu.kanade.tachiyomi.ui.manga.RadarRepairCandidate
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.migration.usecases.MigrationMetadata
import mihon.domain.migration.usecases.migrationLibraryStamp
import mihon.domain.source.interactor.UpdateMangaFromRemote
import okio.buffer
import okio.source
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.ChapterCoverage
import tachiyomi.domain.chapter.service.ChapterIdentity
import tachiyomi.domain.chapter.service.ChapterMigrationPlan
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.declaredAliases
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

data class DuplicateDisplayItem(
    val pair: DuplicateMangaPair,
    val firstSourceName: String,
    val secondSourceName: String,
    val firstChapterCount: Int = 0,
    val firstLatestChapter: Double = -1.0,
    val firstReadCount: Int = 0,
    val firstMaxReadChapter: Double = -1.0,
    val secondChapterCount: Int = 0,
    val secondLatestChapter: Double = -1.0,
    val secondReadCount: Int = 0,
    val secondMaxReadChapter: Double = -1.0,
) {
    val pairKey: String
        get() = TakimiLibraryAudit.makePairKey(pair.firstMangaId, pair.secondMangaId)

    val recommendedKeepFirst: Boolean
        get() = when {
            firstChapterCount != secondChapterCount -> firstChapterCount > secondChapterCount
            abs(firstLatestChapter - secondLatestChapter) > 0.001 -> firstLatestChapter > secondLatestChapter
            firstReadCount != secondReadCount -> firstReadCount > secondReadCount
            else -> firstMaxReadChapter >= secondMaxReadChapter
        }

    val recommendedKeepId: Long
        get() = if (recommendedKeepFirst) pair.firstMangaId else pair.secondMangaId

    val recommendedDropId: Long
        get() = if (recommendedKeepFirst) pair.secondMangaId else pair.firstMangaId

    val recommendedKeepSourceName: String
        get() = if (recommendedKeepFirst) firstSourceName else secondSourceName
}

object TakimiV21Coordinator {

    private data class CoverHashKey(val path: String, val length: Long, val modified: Long)
    private val duplicateCoverHashes = android.util.LruCache<CoverHashKey, Long>(2048)

    val actionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var cachedDuplicatesList: List<DuplicateDisplayItem>? = null

    fun getCachedDuplicates(): List<DuplicateDisplayItem>? = cachedDuplicatesList

    fun clearCachedDuplicates() {
        cachedDuplicatesList = null
    }

    fun removeCachedDuplicatePair(firstId: Long, secondId: Long) {
        val current = cachedDuplicatesList ?: return
        val key = TakimiLibraryAudit.makePairKey(firstId, secondId)
        cachedDuplicatesList = current.filterNot { it.pairKey == key }
    }

    suspend fun pruneCachedDuplicatesAgainstLibrary(): List<DuplicateDisplayItem>? = withIOContext {
        val cached = cachedDuplicatesList ?: return@withIOContext null
        val favoriteIds = runCatching {
            Injekt.get<GetLibraryManga>().await().map { it.manga.id }.toSet()
        }.getOrNull() ?: return@withIOContext cached
        val dismissed = TakimiLibraryAudit.dismissedDuplicatePairs.value
        val pruned = cached.filter { item ->
            item.pair.firstMangaId in favoriteIds &&
                item.pair.secondMangaId in favoriteIds &&
                item.pairKey !in dismissed
        }
        cachedDuplicatesList = pruned
        pruned
    }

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

    // KMK --> Serialize a confirmed selection with the last lock check of the bulk sorter.
    private val categoryWriteMutex = Mutex()

    internal suspend fun applyManualCategorySelection(
        manga: Manga,
        include: List<Long>,
        exclude: List<Long>? = null,
    ): Boolean = categoryWriteMutex.withLock {
        val current = Injekt.get<GetCategories>().await(manga.id).map { it.id }.filter { it > 0L }.toSet()
        val selected = if (exclude == null) include else ((current - exclude.toSet()) + include).toList()
        val saved = Injekt.get<SetMangaCategories>().awaitIfUnchanged(
            manga.id,
            manga.source,
            manga.url,
            current,
            selected,
        )
        if (saved) onManualCategoryChange(manga.id, selected)
        saved
    }
    // KMK <--

    fun onManualCategoryChange(
        mangaId: Long,
        newCategoryIds: List<Long>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        TakimiCategoryRuleEngine.markManuallyCategorized(mangaId)
        val frozenCatId = TakimiLibraryAudit.frozenByMangaId.value[mangaId]?.frozenCategoryId
        if (frozenCatId != null && frozenCatId !in newCategoryIds) {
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

    suspend fun runBulkCategorySort(respectManualLocks: Boolean = true): Pair<Int, Int> = withIOContext {
        val getCategories = Injekt.get<GetCategories>()
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val setMangaCategories = Injekt.get<SetMangaCategories>()
        val sourceManager = Injekt.get<SourceManager>()

        val validIds = getCategories.await()
            .filterNot(Category::isSystemCategory)
            .map { it.id }
            .toSet()
        if (validIds.isEmpty()) return@withIOContext 0 to 0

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
        val candidateById = candidates.associateBy { it.mangaId }
        // KMK -->
        val originalUrls = library.associate { it.manga.id to it.manga.url }
        // KMK <--
        val getManga = Injekt.get<GetManga>()
        for (plan in plans) {
            val original = candidateById[plan.mangaId] ?: continue
            val current = getManga.await(plan.mangaId) ?: continue
            // KMK -->
            if (current.source != original.sourceId || current.url != originalUrls[current.id]) continue
            // KMK <--
            if (!current.favorite || TakimiMetadataStore.isPinned(plan.mangaId)) continue
            if (TakimiLibraryAudit.isFrozen(plan.mangaId)) continue
            if (respectManualLocks && plan.mangaId in TakimiCategoryRuleEngine.manualLockedIds.value) continue
            val currentCategories = getCategories.await(plan.mangaId)
                .filterNot(Category::isSystemCategory).map { it.id }.toSet()
            if (currentCategories != original.currentCategoryIds.toSet()) continue
            val currentValidIds = getCategories.await().filterNot(Category::isSystemCategory).map { it.id }.toSet()
            val freshPlan = TakimiCategoryRuleEngine.planBulkSort(
                library = listOf(
                    original.copy(
                        sourceId = current.source,
                        sourceName = sourceManager.get(current.source)?.name.orEmpty(),
                        title = current.title,
                        genres = current.genre.orEmpty(),
                        status = mapMangaStatus(current.status),
                        rating = TakimiMetadataStore.getRating(current.id),
                        currentCategoryIds = currentCategories.toList(),
                        isPinned = TakimiMetadataStore.isPinned(current.id),
                    ),
                ),
                validCategoryIds = currentValidIds,
                frozenMangaIds = TakimiLibraryAudit.frozenByMangaId.value.keys,
                respectManualLocks = respectManualLocks,
            ).firstOrNull() ?: continue
            // KMK -->
            categoryWriteMutex.withLock {
                if (respectManualLocks && current.id in TakimiCategoryRuleEngine.manualLockedIds.value) return@withLock
                if (TakimiLibraryAudit.isFrozen(current.id) || TakimiMetadataStore.isPinned(current.id)) return@withLock
                val saved = setMangaCategories.awaitIfUnchanged(
                    current.id,
                    current.source,
                    current.url,
                    currentCategories,
                    freshPlan.targetCategoryIds,
                )
                if (saved) moved++
            }
            // KMK <--
        }
        moved to library.size
    }

    suspend fun ensureFrozenCategoryId(
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Long {
        val getCategories = Injekt.get<GetCategories>()
        val existing = getCategories.await().filterNot(Category::isSystemCategory)
        val savedId = preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).get()
        if (savedId > 0L && existing.any { it.id == savedId }) {
            return savedId
        }
        val named = existing.filter {
            it.name.equals(TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME, ignoreCase = true)
        }
        if (named.size > 1) return -1L
        val byName = named.singleOrNull()
        if (byName != null) {
            preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).set(byName.id)

            return byName.id
        }

        val createCat = Injekt.get<CreateCategoryWithName>()
        createCat.await(TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME)
        val created = getCategories.await()
            .filterNot(Category::isSystemCategory)
            .firstOrNull { it.name == TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME }
            ?: return -1L

        preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).set(created.id)

        return created.id
    }

    private val freezeMutex = Mutex()

    // Read only candidates with missing fields. One state-file write, no per-title
    // repair writes during a bulk audit, and no network calls.
    private suspend fun repairLegacyFrozenIdentities() {
        val legacy = TakimiLibraryAudit.frozenByMangaId.value.values.filter { it.needsIdentityRepair }
        if (legacy.isEmpty()) return
        // KMK --> Use the same unique-owner and shelf snapshot for repair, review and diagnostic counts.
        val repairs = Injekt.get<DatabaseHandler>().await(inTransaction = true) {
            reviewEntries(legacy).mapNotNull { entry -> entry.repair?.let { entry.record to it } }
        }
        // KMK <--
        if (repairs.isNotEmpty()) TakimiLibraryAudit.repairFrozenIdentities(repairs)
    }

    // KMK -->
    private suspend fun tachiyomi.data.Database.reviewEntries(records: List<FrozenMangaRecord>): List<FrozenReviewEntry> = buildList {
        for (batch in records.chunked(400)) {
            currentCoroutineContext().ensureActive()
            val ids = batch.map { it.mangaId }
            val owners = mangasQueries.getPortableMangasByIds(ids, MangaMapper::mapManga).executeAsList().associateBy { it.id }
            val categories = categoriesQueries.getSyncCategoryIdsByMangaIds(ids).executeAsList().groupBy { it.manga_id }
            for (record in batch) {
                val owner = owners[record.mangaId] ?: continue
                val shelves = categories[owner.id].orEmpty().map { it.category_id }.filter { it > 0L }.toSet()
                val entry = FrozenReviewEntry(record, owner.title, owner.source, owner.url, owner.favorite, shelves)
                add(entry)
            }
        }
    }

    internal suspend fun frozenCandidates(): FrozenReview = withIOContext {
        val pending = TakimiLibraryAudit.exportFrozenRecordsStrict().filter { it.needsIdentityRepair }
        val owners = Injekt.get<DatabaseHandler>().await(inTransaction = true) { reviewEntries(pending) }
        FrozenReview(pending.size, owners)
    }

    internal suspend fun frozenReviewCounts(): Map<String, Int> {
        val pending = TakimiLibraryAudit.exportFrozenRecordsStrict().filter { it.needsIdentityRepair }
        if (pending.isEmpty()) return emptyMap()
        val owners = Injekt.get<DatabaseHandler>().await(inTransaction = true) { reviewEntries(pending) }
        return owners.groupingBy { it.reviewReason }.eachCount().toMutableMap().apply {
            if (owners.size < pending.size) put("owner_missing_or_ambiguous", pending.size - owners.size)
        }
    }

    internal suspend fun confirmFrozenReview(selected: List<FrozenReviewEntry>): Boolean = withIOContext {
        eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate.mutex.withLock {
            freezeMutex.withLock {
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    val live = reviewEntries(selected.map { it.record })
                    live == selected && TakimiLibraryAudit.applyFrozenReview(live)
                }
            }
        }
    }
    // KMK <--

    internal suspend fun repairLegacyFrozenRecordsBeforeUpdate() = withIOContext {
        freezeMutex.withLock { repairLegacyFrozenIdentities() }
    }

    suspend fun runAutoFreezeAudit(
        force: Boolean = false,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Pair<Int, Int> = freezeMutex.withLock {
        runAutoFreezeLocked(force, preferenceStore)
    }

    private suspend fun runAutoFreezeLocked(
        force: Boolean,
        preferenceStore: PreferenceStore,
    ): Pair<Int, Int> = withIOContext {
        val enabled = preferenceStore.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false).get()
        if (!force && !enabled) return@withIOContext 0 to 0

        val staleDays = preferenceStore.getInt(TakimiLibraryAudit.STALE_DAYS_PREF_KEY, 90).get()
        val skipPinned = preferenceStore.getBoolean(TakimiLibraryAudit.SKIP_PINNED_PREF_KEY, true).get()
        val frozenCatId = ensureFrozenCategoryId(preferenceStore)
        if (frozenCatId <= 0L) return@withIOContext 0 to 0

        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()

        repairLegacyFrozenIdentities()
        val library = getLibraryManga.await().distinctBy { it.manga.id }
        val byManga = library.associateBy { it.manga.id }
        for (record in TakimiLibraryAudit.frozenByMangaId.value.values) {
            val current = byManga[record.mangaId] ?: continue
            if (record.sourceId != current.manga.source || record.mangaUrl != current.manga.url) continue
            val categories = Injekt.get<GetCategories>().await(record.mangaId)
                .filterNot(Category::isSystemCategory).map { it.id }.toSet()
            if (record.frozenCategoryId !in categories &&
                TakimiLibraryAudit.frozenByMangaId.value[record.mangaId] == record
            ) {
                // A crash before the category write, completed restore, or manual edit:
                // keep the actual shelves intact and exempt from immediate re-freezing.
                TakimiLibraryAudit.markManuallyUnfrozen(record.mangaId)
            }
        }
        val snapshots = library.mapNotNull { lib ->
            val m = lib.manga
            if (!m.favorite || m.isLocal() || m.status.toInt() != SManga.ONGOING) return@mapNotNull null
            if (!force && !preferenceStore.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false).get()) return@mapNotNull null
            // An active bridge means the primary's release dates alone are insufficient.
            if (TakimiChapterBridgeStore.getLinkForPrimary(m.id) != null) return@mapNotNull null
            val chapters = runBridgeCatching { getChapters.await(m.id, applyFilter = false) }
                .getOrNull() ?: return@mapNotNull null
            val maxNum = chapters.maxOfOrNull { it.chapterNumber } ?: -1.0
            val maxTs = chapters.maxOfOrNull { ch -> if (ch.dateUpload > 0L) ch.dateUpload else ch.dateFetch } ?: 0L
            AuditMangaSnapshot(
                mangaId = m.id,
                sourceId = m.source,
                mangaUrl = m.url,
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
            if (TakimiChapterBridgeStore.getLinkForPrimary(plan.mangaId) != null) continue
            val live = Injekt.get<GetManga>().await(plan.mangaId) ?: continue
            if (!live.favorite || live.source != snap.sourceId || live.url != snap.mangaUrl || live.status.toInt() != SManga.ONGOING) continue
            val currentCategories = Injekt.get<GetCategories>().await(plan.mangaId)
                .filterNot(Category::isSystemCategory).map { it.id }.toSet()
            if (currentCategories != snap.categoryIds.toSet()) continue
            if (skipPinned && TakimiMetadataStore.isPinned(plan.mangaId)) continue
            val latestChapters = getChapters.await(plan.mangaId, applyFilter = false)
            val latestNumber = latestChapters.maxOfOrNull { it.chapterNumber } ?: -1.0
            val latestDate = latestChapters.maxOfOrNull { ch -> if (ch.dateUpload > 0L) ch.dateUpload else ch.dateFetch } ?: 0L
            if (latestNumber != snap.latestChapterNumber || latestDate != snap.latestChapterTimestamp) continue
            if (!force && !preferenceStore.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false).get()) break
            // KMK -->
            val record = TakimiLibraryAudit.commitFrozen(snap, frozenCatId) ?: continue
            if (applyPendingFreeze(record, skipPinned)) frozenCount++
            // KMK <--
        }
        frozenCount to library.size
    }

    // KMK -->
    internal suspend fun applyPendingFreeze(record: FrozenMangaRecord, skipPinned: Boolean): Boolean {
        val id = record.mangaId
        val source = record.sourceId ?: return false
        val url = record.mangaUrl ?: return false
        if (TakimiLibraryAudit.frozenByMangaId.value[id] !== record) return false
        // Pinning, a bridge or a manual shelf change may have happened during the file write.
        val eligible = (!skipPinned || !TakimiMetadataStore.isPinned(id)) &&
            TakimiChapterBridgeStore.getLinkForPrimary(id) == null
        val moved = eligible && Injekt.get<SetMangaCategories>().awaitIfUnchanged(
            id,
            source,
            url,
            record.originalCategoryIds.toSet(),
            listOf(record.frozenCategoryId),
        )
        // If a query fails or the coroutine is cancelled, leave the journal for recovery.
        val actual = Injekt.get<GetCategories>().await(id).filterNot(Category::isSystemCategory).map { it.id }.toSet()
        if (record.frozenCategoryId !in actual) TakimiLibraryAudit.finishFrozenRecord(record)
        return moved && actual == setOf(record.frozenCategoryId) &&
            TakimiLibraryAudit.frozenByMangaId.value[id] === record
    }
    // KMK <--

    // KMK -->
    internal suspend fun onMangaChaptersUpdated(manga: Manga, newChapters: List<Chapter>): List<Chapter> {
        val id = manga.id
        val link = TakimiChapterBridgeStore.getLinkForPrimary(id)
        if (TakimiLibraryAudit.isFrozen(id)) {
            // A failed category restore has its own recovery path. It must not skip the bridge.
            runBridgeCatching {
                val current = Injekt.get<GetChaptersByMangaId>().awaitStrict(id, applyFilter = false)
                restoreFrozenAfterUpdate(manga, newChapters.size, current)
            }
        }
        val unread = newChapters.filterNot { it.read }
        if (link == null) return unread
        return unreadAfterBridge(
            id,
            unread,
            reconcile = {
                if (TakimiChapterBridgeStore.getLinkForPrimary(id) == link) {
                    reconcileBridgeReturningMarkedChapters(id)
                } else {
                    emptySet()
                }
            },
            readBack = { Injekt.get<GetChaptersByMangaId>().awaitStrict(id, applyFilter = false) },
        )
    }
    // KMK <--

    /** Retry a previously interrupted thaw even if this fetch did not insert another chapter. */
    internal suspend fun retryFrozenRestoreAfterUpdate(manga: Manga) {
        if (!TakimiLibraryAudit.isFrozen(manga.id)) return
        val chapters = Injekt.get<GetChaptersByMangaId>().await(manga.id, applyFilter = false)
        restoreFrozenAfterUpdate(manga, 0, chapters)
    }

    private suspend fun restoreFrozenAfterUpdate(
        manga: Manga,
        addedChaptersCount: Int,
        chapters: List<tachiyomi.domain.chapter.model.Chapter>,
    ) {
        if (!TakimiLibraryAudit.isFrozen(manga.id)) return
        freezeMutex.withLock {
            val previous = TakimiLibraryAudit.frozenByMangaId.value[manga.id]
            if (previous?.needsIdentityRepair == true) {
                val live = uniqueLiveManga(manga)
                if (live != null) {
                    val shelves = Injekt.get<GetCategories>().await(live.id)
                        .filterNot(Category::isSystemCategory).map { it.id }.toSet()
                    val repaired = previous.recoverIdentity(live.source, live.url, live.favorite, shelves)
                    if (repaired != null) TakimiLibraryAudit.repairFrozenIdentities(listOf(previous to repaired))
                }
            }
            val record = TakimiLibraryAudit.frozenByMangaId.value[manga.id]
            if (record != null && record.sourceId == manga.source && record.mangaUrl == manga.url) {
                val validCatIds = Injekt.get<GetCategories>().await()
                    .filterNot(Category::isSystemCategory)
                    .map { it.id }
                    .toSet()
                val maxNum = chapters.maxOfOrNull { it.chapterNumber } ?: -1.0
                val maxTs = chapters.maxOfOrNull { ch -> if (ch.dateUpload > 0L) ch.dateUpload else ch.dateFetch } ?: 0L
                val plan = TakimiLibraryAudit.evaluateAutoRestoreOnUpdate(
                    mangaId = manga.id,
                    addedChaptersCount = addedChaptersCount,
                    latestChapterNumber = maxNum,
                    latestChapterTimestamp = maxTs,
                    existingValidCategoryIds = validCatIds,
                )
                if (plan != null) {
                    val current = Injekt.get<GetManga>().await(manga.id)
                    val currentCats = Injekt.get<GetCategories>().await(manga.id)
                        .filterNot(Category::isSystemCategory).map { it.id }.toSet()
                    if (current?.favorite == true && current.source == record.sourceId &&
                        current.url == record.mangaUrl && currentCats == setOf(record.frozenCategoryId) &&
                        TakimiLibraryAudit.frozenByMangaId.value[manga.id] == record
                    ) {
                        if (!Injekt.get<SetMangaCategories>().awaitIfUnchanged(
                                manga.id,
                                manga.source,
                                manga.url,
                                currentCats,
                                plan.restoreCategoryIds,
                            )
                        ) {
                            return@withLock
                        }
                        val actual = Injekt.get<GetCategories>().await(manga.id)
                            .filterNot(Category::isSystemCategory).map { it.id }.toSet()
                        // KMK -->
                        if (actual == plan.restoreCategoryIds.toSet()) TakimiLibraryAudit.finishFrozenRecord(record)
                        // KMK <--
                    }
                }
            }
        }
    }

    suspend fun reconcileBridgeForPrimary(
        primaryMangaId: Long,
        preloadedChapters: List<tachiyomi.domain.chapter.model.Chapter>? = null,
    ): Int = reconcileBridgeReturningMarkedIds(primaryMangaId, preloadedChapters).size

    // KMK -->
    suspend fun reconcileBridgeReturningMarkedIds(
        primaryMangaId: Long,
        preloadedChapters: List<Chapter>? = null,
    ): Set<Long> = reconcileBridgeReturningMarkedChapters(primaryMangaId, preloadedChapters).mapTo(mutableSetOf()) { it.id }

    private suspend fun reconcileBridgeReturningMarkedChapters(
        primaryMangaId: Long,
        preloadedChapters: List<Chapter>? = null,
    ): Set<Chapter> {
        // KMK <--
        if (!TakimiChapterBridgeStore.isStorageAvailable()) return emptySet()
        var recoveringLink = TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) ?: return emptySet()
        val getManga = Injekt.get<GetManga>()
        val primaryManga = getManga.awaitStrict(primaryMangaId) ?: return emptySet()
        if (!primaryManga.favorite || uniqueLiveManga(primaryManga) == null) return emptySet()
        val chapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(primaryMangaId, applyFilter = false)
        if (chapters.isEmpty() || (preloadedChapters != null && preloadedChapters != chapters)) return emptySet()

        if (recoveringLink.pendingPortableReads.isNotEmpty()) {
            val donors = recoveringLink.pendingPortableReads.map { it.donorSourceId to it.donorUrl }.distinct()
            for ((sourceId, url) in donors) {
                val donor = getManga.awaitAllExact(url, sourceId).singleOrNull() ?: continue
                val donorChapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(donor.id, applyFilter = false)
                val recovered = TakimiChapterBridgeStore.resolvePortableReads(recoveringLink, donor, donorChapters)
                if (TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) != recovered) return emptySet()
                recoveringLink = recovered
            }
        }
        if (recoveringLink.readChapterNumbers.any { number -> recoveringLink.readRecords.none { it.chapterNumber == number } }) {
            val donor = getManga.awaitStrict(recoveringLink.bridgeMangaId)
            if (donor != null && donor.source == recoveringLink.bridgeSourceId && donor.url == recoveringLink.bridgeUrl &&
                uniqueLiveManga(donor) != null
            ) {
                val donorChapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(donor.id, applyFilter = false)
                val recovered = TakimiChapterBridgeStore.recoverLegacyReads(recoveringLink, donor, donorChapters)
                if (TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) != recovered) return emptySet()
                recoveringLink = recovered
            }
        }

        val link = recoveringLink

        if (link.readRecords.isNotEmpty()) {
            // Structured reads must be resolved against complete, unfiltered local lists.
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val primary = getChapters.awaitStrict(primaryMangaId, applyFilter = false)
            if (primary.isEmpty()) return emptySet()
            val requested = mutableSetOf<Long>()
            val donorSnapshots = mutableMapOf<Manga, List<tachiyomi.domain.chapter.model.Chapter>>()
            // Never combine parts belonging to different donor editions.
            for ((donorId, records) in link.readRecords.groupBy { it.donorMangaId }) {
                val donor = getManga.awaitStrict(donorId) ?: continue
                if (uniqueLiveManga(donor) == null) continue
                val valid = records.filter { it.donorSourceId == donor.source && it.donorUrl == donor.url }
                if (valid.isEmpty() || donorId == primaryMangaId) continue
                val byChapter = valid.groupBy { it.chapterId }
                val donorChapters = getChapters.awaitStrict(donorId, applyFilter = false)
                donorSnapshots[donor] = donorChapters
                val source = donorChapters.map { ch ->
                    val tracked = byChapter[ch.id].orEmpty().any {
                        it.chapterUrl == ch.url && it.chapterName == ch.name &&
                            it.chapterNumber == ch.chapterNumber
                    }
                    ch.copy(read = ch.read && tracked)
                }
                if (source.isEmpty()) continue
                // Reuse the migration planner: complete parts must come from one
                // translation, not an accidental union of multiple scanlators.
                for (match in ChapterMigrationPlan.resolve(source, primary)) {
                    if (!match.target.read && match.evidence?.allRead == true) requested += match.target.id
                }
            }
            if (TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) != link) return emptySet()
            if (requested.isEmpty()) {
                // Close only when the current donor's entire known chapter list is
                // represented on primary, including internal gaps, and all tracked reads
                // are confirmed there. Unknown mappings keep the bridge alive.
                val donor = getManga.awaitStrict(link.bridgeMangaId) ?: return emptySet()
                if (donor.source != link.bridgeSourceId || donor.url != link.bridgeUrl ||
                    uniqueLiveManga(donor) == null
                ) {
                    return emptySet()
                }
                val donorChapters = getChapters.awaitStrict(donor.id, applyFilter = false)
                if (donorChapters.isEmpty()) return emptySet()
                if (link.readRecords.any {
                        it.donorMangaId != donor.id ||
                            it.donorSourceId != donor.source || it.donorUrl != donor.url
                    }
                ) {
                    return emptySet()
                }
                val donorById = donorChapters.associateBy { it.id }
                val trackedIds = link.readRecords.map { record ->
                    val ch = donorById[record.chapterId] ?: return emptySet()
                    if (!ch.read || ch.url != record.chapterUrl || ch.name != record.chapterName ||
                        ch.chapterNumber != record.chapterNumber
                    ) {
                        return emptySet()
                    }
                    ch.id
                }.toSet()
                if (link.readChapterNumbers.any { number ->
                        link.readRecords.none { it.chapterNumber == number }
                    }
                ) {
                    return emptySet()
                }
                if (donorChapters.none { it.chapterNumber >= link.maxBridgedChapter }) return emptySet()
                val covered = ChapterMigrationPlan.resolve(primary, donorChapters).all { match ->
                    val evidence = match.evidence
                    evidence != null && (match.target.id !in trackedIds || evidence.allRead)
                }
                if (covered &&
                    uniqueLiveManga(primaryManga) != null && uniqueLiveManga(donor) != null &&
                    getChapters.awaitStrict(primaryMangaId, applyFilter = false) == primary &&
                    getChapters.awaitStrict(donor.id, applyFilter = false) == donorChapters
                ) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    mihon.domain.migration.usecases.TakimiMigrationJournal.commitBridgeChangeIfPermitted(primaryMangaId, donor.id) {
                        TakimiChapterBridgeStore.completeVerifiedBridge(link)
                    }
                }
                return emptySet()
            }
            // Revalidate both sides inside the DB transaction, not only the chapter IDs.
            // The bridge file remains a separate store; do not hold its lock across DB calls.
            return Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                if (uniqueLiveManga(primaryManga) == null ||
                    getChapters.awaitStrict(primaryMangaId, applyFilter = false) != primary
                ) {
                    return@await emptySet<Chapter>()
                }
                for ((donor, expected) in donorSnapshots) {
                    if (uniqueLiveManga(donor) == null ||
                        getChapters.awaitStrict(donor.id, applyFilter = false) != expected
                    ) {
                        return@await emptySet<Chapter>()
                    }
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!TakimiChapterBridgeStore.isStorageAvailable() ||
                    TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId) != link
                ) {
                    return@await emptySet<Chapter>()
                }
                Injekt.get<UpdateChapter>().awaitAllStrict(requested.map { ChapterUpdate(id = it, read = true) })
                // KMK --> Preserve verified identities in case a subsequent read fails.
                val confirmed = getChapters.awaitStrict(primaryMangaId, applyFilter = false)
                    .filter { it.read && it.id in requested }.toSet()
                check(confirmed.map { it.id }.toSet() == requested) { "Bridge progress write was incomplete" }
                confirmed
                // KMK <--
            }
        }

        // Unresolved numeric-only records are not evidence for marking chapters read.
        return emptySet()
    }

    suspend fun findLibraryDuplicates(forceRefresh: Boolean = false): List<DuplicateDisplayItem> = withIOContext {
        if (!forceRefresh) {
            pruneCachedDuplicatesAgainstLibrary()?.let { return@withIOContext it }
        }
        // KMK -->
        TakimiTimings.measure(TakimiTimings.Metric.DUPLICATE_SCAN) { scanLibraryDuplicates() }
    }

    private suspend fun scanLibraryDuplicates(): List<DuplicateDisplayItem> {
        // KMK <--
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val sourceManager = Injekt.get<SourceManager>()
        val coverCache = Injekt.get<CoverCache>()
        val library = getLibraryManga.await().distinctBy { it.manga.id }
        // Only public catalog trackers: server-local IDs may overlap across installations.
        val publicCatalogs = setOf(1L, 2L, 3L, 4L, 5L, 7L)
        val tracksByManga = library.map { it.manga.id }.chunked(400)
            .flatMap { ids ->
                Injekt.get<tachiyomi.domain.track.repository.TrackRepository>().getTracksByMangaIds(ids)
            }
            .filter { it.trackerId in publicCatalogs && it.remoteId > 0L }
            .groupBy { it.mangaId }
        val snapshots = library.map { lib ->
            val m = lib.manga
            val altTitles = buildList {
                if (m.ogTitle.isNotBlank() && m.ogTitle != m.title) add(m.ogTitle)
                addAll(m.declaredAliases())
            }.distinct()
            val coverHash = runBridgeCatching {
                val file = coverCache.getCoverFile(m.thumbnailUrl)
                if (file != null && file.isFile && file.length() > 0L) {
                    val key = CoverHashKey(file.absolutePath, file.length(), file.lastModified())
                    duplicateCoverHashes.get(key) ?: file.source().buffer().use {
                        TakimiBannerFilterStore.computeDHash(it)
                    }?.takeIf { file.length() == key.length && file.lastModified() == key.modified }
                        ?.also { duplicateCoverHashes.put(key, it) }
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
                sourceTitle = m.ogTitle,
                coverDHash = coverHash,
                author = m.author,
                artist = m.artist,
                catalogIds = tracksByManga[m.id].orEmpty().map {
                    tachiyomi.core.common.util.TakimiTitleEngine.CatalogId(it.trackerId, it.remoteId)
                }.toSet(),
            )
        }
        val rawPairs = TakimiLibraryAudit.findPotentialDuplicates(snapshots)
        val involvedIds = rawPairs.flatMap { listOf(it.firstMangaId, it.secondMangaId) }.toSet()
        data class LocalDupStats(val count: Int, val latest: Double, val readCount: Int, val maxRead: Double)
        val statsById = HashMap<Long, LocalDupStats>(involvedIds.size)
        for (id in involvedIds) {
            val chs = runCatching { getChapters.await(id, applyFilter = false) }.getOrDefault(emptyList())
            val bridgedMax = TakimiChapterBridgeStore.getLinkForPrimary(id)?.maxReadBridgedChapter ?: -1.0
            val latest = chs.maxOfOrNull { it.chapterNumber } ?: -1.0
            val readCount = chs.count { it.read }
            val localMaxRead = chs.filter { it.read }.maxOfOrNull { it.chapterNumber } ?: -1.0
            statsById[id] = LocalDupStats(
                count = chs.size,
                latest = latest,
                readCount = readCount,
                maxRead = maxOf(localMaxRead, bridgedMax),
            )
        }
        val items = rawPairs.map { pair ->
            val s1 = statsById[pair.firstMangaId] ?: LocalDupStats(0, -1.0, 0, -1.0)
            val s2 = statsById[pair.secondMangaId] ?: LocalDupStats(0, -1.0, 0, -1.0)
            DuplicateDisplayItem(
                pair = pair,
                firstSourceName = sourceManager.get(pair.firstSourceId)?.name ?: "ID ${pair.firstSourceId}",
                secondSourceName = sourceManager.get(pair.secondSourceId)?.name ?: "ID ${pair.secondSourceId}",
                firstChapterCount = s1.count,
                firstLatestChapter = s1.latest,
                firstReadCount = s1.readCount,
                firstMaxReadChapter = s1.maxRead,
                secondChapterCount = s2.count,
                secondLatestChapter = s2.latest,
                secondReadCount = s2.readCount,
                secondMaxReadChapter = s2.maxRead,
            )
        }
        cachedDuplicatesList = items
        return items
    }

    /**
     * Локальное безопасное OR-слияние дубля [dropMangaId] в [keepMangaId]:
     * переносит прочитанные главы (включая Мост), закладки, историю, категории, треки и сторы TakimiSU,
     * никогда не сбрасывая уже прочитанное на [keepMangaId], затем убирает [dropMangaId] из библиотеки.
     */
    suspend fun mergeDuplicatePair(
        keepMangaId: Long,
        dropMangaId: Long,
    ): Boolean = withIOContext {
        try {
            mihon.domain.migration.usecases.MigrateMangaUseCase.withMigrationLocks {
                Injekt.get<mihon.domain.migration.usecases.MigrateMangaUseCase>().recoverLocked()
                mergeDuplicatePairLocked(keepMangaId, dropMangaId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun mergeDuplicatePairLocked(
        keepMangaId: Long,
        dropMangaId: Long,
    ): Boolean = withIOContext {
        if (!mihon.domain.migration.usecases.TakimiMigrationJournal.canStart(dropMangaId, keepMangaId)) return@withIOContext false
        val getManga = Injekt.get<GetManga>()
        val keepManga = getManga.awaitStrict(keepMangaId) ?: return@withIOContext false
        val dropManga = getManga.awaitStrict(dropMangaId) ?: return@withIOContext false
        if (!keepManga.favorite || !dropManga.favorite) return@withIOContext false
        if (!TakimiChapterBridgeStore.canMigratePrimary(dropMangaId, keepMangaId, true)) return@withIOContext false

        val getChapters = Injekt.get<GetChaptersByMangaId>()
        val updateChapter = Injekt.get<UpdateChapter>()
        val getHistory = Injekt.get<GetHistory>()
        val upsertHistory = Injekt.get<UpsertHistory>()
        val getCategories = Injekt.get<GetCategories>()
        val setMangaCategories = Injekt.get<SetMangaCategories>()
        val trackRepository = Injekt.get<tachiyomi.domain.track.repository.TrackRepository>()
        val coverCache = Injekt.get<CoverCache>()
        val mangaRepository = Injekt.get<MangaRepository>()

        val keepChapters = getChapters.awaitStrict(keepMangaId, applyFilter = false)
        val dropChapters = getChapters.awaitStrict(dropMangaId, applyFilter = false)
        if (keepChapters.isEmpty() || dropChapters.isEmpty()) return@withIOContext false

        if (tachiyomi.domain.chapter.service.ChapterMigrationPlan.uncoveredProgress(
                dropChapters,
                keepChapters,
                dropManga.source == keepManga.source,
            ).isNotEmpty()
        ) {
            return@withIOContext false
        }

        val dropBridgeLink = TakimiChapterBridgeStore.getLinkForPrimary(dropMangaId)
        // A single primary supports only one donor. Do not discard another active bridge.
        if (dropBridgeLink != null && TakimiChapterBridgeStore.getLinkForPrimary(keepMangaId) != null) {
            return@withIOContext false
        }

        val dropHistoryByChapterId = getHistory.await(dropMangaId)
            .associateBy { it.chapterId }
        val keepHistoryByChapterId = getHistory.await(keepMangaId).associateBy { it.chapterId }

        val mergedDateAdded = when {
            keepManga.dateAdded > 0L && dropManga.dateAdded > 0L -> minOf(keepManga.dateAdded, dropManga.dateAdded)
            keepManga.dateAdded <= 0L && dropManga.dateAdded > 0L -> dropManga.dateAdded
            else -> null
        }
        val journal = mihon.domain.migration.usecases.TakimiMigrationJournal
        var checkpoint = mihon.domain.migration.usecases.TakimiMigrationJournal.Entry(
            original = mihon.domain.migration.usecases.TakimiMigrationJournal.Identity(dropMangaId, dropManga.source, dropManga.url),
            destination = mihon.domain.migration.usecases.TakimiMigrationJournal.Identity(keepMangaId, keepManga.source, keepManga.url),
            replace = true,
            flags = 0,
            originalDateAdded = dropManga.dateAdded,
            originalFavorite = true,
            originalBridge = dropBridgeLink,
            operationId = java.util.UUID.randomUUID().toString(),
            destinationFavoriteBefore = keepManga.favorite,
            destinationDateAddedBefore = keepManga.dateAdded,
            destinationDateAddedAfter = mergedDateAdded ?: keepManga.dateAdded,
            // KMK -->
            originalRevision = dropManga.version,
            // KMK <--
        )
        if (!journal.begin(checkpoint)) return@withIOContext false
        // KMK -->
        fun advance(stage: mihon.domain.migration.usecases.TakimiMigrationJournal.Stage, destinationRevision: Long? = null): Boolean {
            checkpoint = journal.advance(checkpoint, stage, destinationRevision) ?: return false
            return true
        }
        // KMK <--

        val chapterUpdates = mutableListOf<ChapterUpdate>()
        val historyUpdates = mutableListOf<HistoryUpdate>()

        val matches = tachiyomi.domain.chapter.service.ChapterMigrationPlan.resolve(dropChapters, keepChapters)
        val exactUsage = matches.filter { it.evidence?.mode == ChapterCoverage.Mode.EXACT }
            .flatMap { it.sourceChapters.map { chapter -> chapter.id } }
            .groupingBy { it }.eachCount()
        for (match in matches) {
            val keepCh = match.target
            val mergedLastPage = maxOf(
                keepCh.lastPageRead,
                tachiyomi.domain.chapter.service.ChapterMigrationPlan.pagePositionSource(
                    match,
                    dropManga.source == keepManga.source,
                )?.lastPageRead ?: 0L,
            )
            if (match.read != keepCh.read || match.bookmark != keepCh.bookmark || mergedLastPage != keepCh.lastPageRead) {
                tachiyomi.domain.chapter.service.ChapterMigrationPlan.progressUpdate(
                    keepCh,
                    keepCh.copy(read = match.read, bookmark = match.bookmark, lastPageRead = mergedLastPage),
                )?.let(chapterUpdates::add)
            }
            val exact = match.sourceChapters.singleOrNull()?.takeIf {
                match.evidence?.mode == ChapterCoverage.Mode.EXACT && exactUsage[it.id] == 1
            }
            if (exact != null) {
                dropHistoryByChapterId[exact.id]?.let { previous ->
                    previous.readAt?.let { readAt ->
                        val existing = keepHistoryByChapterId[keepCh.id]?.readAt
                        if (existing == null || readAt > existing) {
                            historyUpdates += HistoryUpdate(keepCh.id, readAt, 0L)
                        }
                    }
                }
            }
        }

        if (chapterUpdates.isNotEmpty()) {
            val saved = runBridgeCatching {
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    check(getChapters.awaitStrict(keepMangaId, applyFilter = false) == keepChapters)
                    check(getChapters.awaitStrict(dropMangaId, applyFilter = false) == dropChapters)
                    updateChapter.awaitAllStrict(chapterUpdates)
                    val persisted = getChapters.awaitStrict(keepMangaId, applyFilter = false).associateBy { it.id }
                    check(
                        chapterUpdates.none { update ->
                            val actual = persisted[update.id]
                            actual == null || (update.read == true && !actual.read) ||
                                (update.bookmark == true && !actual.bookmark) ||
                                actual.lastPageRead < (update.lastPageRead ?: 0L)
                        },
                    )
                }
            }
            if (saved.isFailure) return@withIOContext false
        }
        val historySaved = runBridgeCatching {
            Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                check(
                    getHistory.await(dropMangaId).associateBy { it.chapterId } == dropHistoryByChapterId &&
                        getHistory.await(keepMangaId).associateBy { it.chapterId } == keepHistoryByChapterId,
                )
                // KMK -->
                val copied = upsertHistory.copyReadTimestamps(historyUpdates)
                // KMK <--
                val saved = getHistory.await(keepMangaId).associateBy { it.chapterId }
                check(
                    copied.all { expected ->
                        saved[expected.chapterId]?.readAt?.let { it >= expected.readAt } == true
                    },
                )
                copied
            }
        }
        val copiedHistory = historySaved.getOrNull() ?: return@withIOContext false

        // Объединяем категории с обеих копий
        val sourceCategorySnapshot = runBridgeCatching {
            Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                val liveKeep = checkNotNull(getManga.awaitStrict(keepMangaId))
                val liveDrop = checkNotNull(getManga.awaitStrict(dropMangaId))
                check(
                    liveKeep.favorite && liveDrop.favorite &&
                        liveKeep.source == keepManga.source && liveKeep.url == keepManga.url &&
                        liveDrop.source == dropManga.source && liveDrop.url == dropManga.url,
                )
                val keepCats = getCategories.await(keepMangaId).map { it.id }.filter { it > 0L }.toSet()
                val dropCats = getCategories.await(dropMangaId).map { it.id }.filter { it > 0L }.toSet()
                val unionCats = keepCats + dropCats
                if (unionCats != keepCats) setMangaCategories.awaitStrict(keepMangaId, unionCats.toList())
                check(getCategories.await(keepMangaId).map { it.id }.filter { it > 0L }.toSet() == unionCats)
                dropCats
            }
        }.getOrElse { return@withIOContext false }

        // Переносим треки, если у оставшейся копии их нет
        val trackSnapshots = runBridgeCatching {
            Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                val liveKeep = checkNotNull(getManga.awaitStrict(keepMangaId))
                val liveDrop = checkNotNull(getManga.awaitStrict(dropMangaId))
                check(
                    liveKeep.favorite && liveDrop.favorite &&
                        liveKeep.source == keepManga.source && liveKeep.url == keepManga.url &&
                        liveDrop.source == dropManga.source && liveDrop.url == dropManga.url,
                )
                val keepTracks = trackRepository.getTracksByMangaId(keepMangaId).associateBy { it.trackerId }
                val dropTracks = trackRepository.getTracksByMangaId(dropMangaId).associateBy { it.trackerId }
                check(
                    dropTracks.all { (id, sourceTrack) ->
                        keepTracks[id]?.let {
                            tachiyomi.domain.track.service.TrackMigrationPolicy.canRetainDestination(sourceTrack, it)
                        } != false
                    },
                ) { "Tracker binding or progress conflict; resolve tracking before merging" }
                val missingTracks = dropTracks.values.filterNot { it.trackerId in keepTracks }
                    .map { it.copy(mangaId = keepMangaId) }
                if (missingTracks.isNotEmpty()) trackRepository.insertAll(missingTracks)
                val saved = trackRepository.getTracksByMangaId(keepMangaId).associateBy { it.trackerId }
                check(
                    missingTracks.all { expected ->
                        saved[expected.trackerId]?.let { actual -> actual.copy(id = expected.id) == expected } == true
                    },
                )
                check(keepTracks.all { (id, track) -> saved[id] == track })
                dropTracks to saved
            }
        }.getOrElse { return@withIOContext false }

        // Переносим кастомную обложку, если у оставшейся её нет
        runBridgeCatching {
            val dropCover = coverCache.getCustomCoverFile(dropMangaId)
            val keepCover = coverCache.getCustomCoverFile(keepMangaId)
            if (dropCover.exists() && dropCover.length() > 0L && !keepCover.exists()) {
                dropCover.inputStream().use { coverCache.setCustomCoverToCache(keepManga, it) }
                check(keepCover.isFile && keepCover.length() > 0L)
            }
        }.getOrElse { return@withIOContext false }

        // Обновляем заметки/дату добавления у keepManga и снимаем dropManga с библиотеки
        val keepNotes = keepManga.notes.orEmpty().trim()
        val dropNotes = dropManga.notes.orEmpty().trim()
        // KMK -->
        val mergedNotes = eu.kanade.tachiyomi.ui.manga.mergeMigrationNotes(keepNotes, dropNotes)
            .takeIf { it != keepNotes }
        // KMK <--

        val mangaUpdates = buildList {
            if (mergedNotes != null || mergedDateAdded != null) {
                add(
                    MangaUpdate(
                        id = keepMangaId,
                        dateAdded = mergedDateAdded,
                        notes = mergedNotes,
                    ),
                )
            }
        }
        // KMK -->
        val savedKeep = runBridgeCatching {
            Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                val liveKeep = checkNotNull(getManga.awaitStrict(keepMangaId))
                val liveDrop = checkNotNull(getManga.awaitStrict(dropMangaId))
                check(
                    liveKeep.migrationLibraryStamp(stagingDestination = true) == keepManga.migrationLibraryStamp(stagingDestination = true) &&
                        liveDrop.migrationLibraryStamp() == dropManga.migrationLibraryStamp() &&
                        liveKeep.notes == keepManga.notes && liveDrop.notes == dropManga.notes,
                )
                if (mangaUpdates.isNotEmpty()) check(mangaRepository.updateAll(mangaUpdates))
                val saved = checkNotNull(getManga.awaitStrict(keepMangaId))
                check(mergedNotes == null || saved.notes == mergedNotes)
                check(mergedDateAdded == null || saved.dateAdded == mergedDateAdded)
                saved.migrationLibraryStamp()
            }
        }.getOrElse { return@withIOContext false }
        val dropMetadata = MigrationMetadata.load(dropMangaId)
        // KMK <--

        // KMK -->
        if (!advance(mihon.domain.migration.usecases.TakimiMigrationJournal.Stage.DESTINATION_SAVED, savedKeep.revision)) return@withIOContext false
        // KMK <--
        // Переносим все сторы TakimiSU и актуализируем Мост
        runBridgeCatching {
            check(MangaNotesStore.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiMetadataStore.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiScanEnhancer.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiScanlatorPinStore.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiMarathonStore.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiCategoryRuleEngine.migrateMangaId(dropMangaId, keepMangaId, false))
            check(TakimiPageBookmarkStore.migrateVerifiedPages(dropMangaId, keepMangaId, dropChapters, keepChapters, dropManga.source == keepManga.source, replace = false, requireComplete = true))
            check(
                TakimiLibraryAudit.migrateMangaId(
                    dropMangaId,
                    keepMangaId,
                    false,
                    from = dropManga,
                    to = keepManga,
                    targetCategories = getCategories.await(keepMangaId).map { it.id }.toSet(),
                ),
            )
            check(advance(mihon.domain.migration.usecases.TakimiMigrationJournal.Stage.METADATA_SAVED))
            check(TakimiChapterBridgeStore.migratePrimaryMangaIdChecked(dropMangaId, keepMangaId, true, dropBridgeLink)) {
                "Chapter bridge changed during duplicate merge"
            }
            check(advance(mihon.domain.migration.usecases.TakimiMigrationJournal.Stage.BRIDGE_SAVED))
            SourceRadar.clearCacheForManga(keepMangaId)
            TakimiReleasePredictor.invalidateManga(keepMangaId)
            TakimiReleasePredictor.invalidateManga(dropMangaId)
            TakimiReleasePredictor.invalidateCache()
            SourceRadar.clearCacheForManga(dropMangaId)
            SourceRadar.clearBrokenError(dropMangaId)
        }.getOrElse { return@withIOContext false }

        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        // KMK -->
        val keepMetadata = MigrationMetadata.current(keepMangaId)
        fun metadataUnchanged() = dropMetadata == MigrationMetadata.current(dropMangaId) &&
            keepMetadata == MigrationMetadata.current(keepMangaId)
        val removed = runBridgeCatching {
            Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                val finalDrop = checkNotNull(getManga.awaitStrict(dropMangaId))
                val finalKeep = checkNotNull(getManga.awaitStrict(keepMangaId))
                check(
                    finalDrop.migrationLibraryStamp() == dropManga.migrationLibraryStamp() &&
                        finalKeep.migrationLibraryStamp() == savedKeep && finalKeep.favorite &&
                        finalDrop.notes == dropManga.notes &&
                        finalKeep.notes == (mergedNotes ?: keepManga.notes),
                )
                // KMK <--
                check(
                    getCategories.await(dropMangaId).map { it.id }.filter { it > 0L }.toSet() == sourceCategorySnapshot &&
                        getCategories.await(keepMangaId).map { it.id }.toSet().containsAll(sourceCategorySnapshot),
                )
                check(
                    trackRepository.getTracksByMangaId(dropMangaId).associateBy { it.trackerId } == trackSnapshots.first &&
                        trackRepository.getTracksByMangaId(keepMangaId).associateBy { it.trackerId } == trackSnapshots.second,
                )
                check(getHistory.await(dropMangaId).associateBy { it.chapterId } == dropHistoryByChapterId)
                val finalHistory = getHistory.await(keepMangaId).associateBy { it.chapterId }
                check(
                    copiedHistory.all { expected ->
                        finalHistory[expected.chapterId]?.readAt?.let { it >= expected.readAt } == true
                    },
                )
                val finalDropChapters = getChapters.awaitStrict(dropMangaId, applyFilter = false)
                check(finalDropChapters == dropChapters)
                val finalKeepChapters = getChapters.awaitStrict(keepMangaId, applyFilter = false)
                check(
                    tachiyomi.domain.chapter.service.ChapterMigrationPlan.uncoveredPersistedProgress(
                        finalDropChapters,
                        finalKeepChapters,
                        finalDrop.source == finalKeep.source,
                    ).isEmpty(),
                )
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                // KMK -->
                check(metadataUnchanged())
                check(mangaRepository.updateAll(listOf(MangaUpdate(id = dropMangaId, favorite = false, dateAdded = 0))))
                val removedDrop = checkNotNull(getManga.awaitStrict(dropMangaId))
                check(!removedDrop.favorite && removedDrop.dateAdded == 0L && removedDrop.version == dropManga.version + 1L)
                check(removedDrop.source == dropManga.source && removedDrop.url == dropManga.url)
                check(getManga.awaitStrict(keepMangaId)?.migrationLibraryStamp() == savedKeep)
                check(metadataUnchanged())
                // A failed final journal write must roll back the SQL removal.
                check(advance(mihon.domain.migration.usecases.TakimiMigrationJournal.Stage.ORIGINAL_REMOVED))
                currentCoroutineContext().ensureActive()
                check(metadataUnchanged())
                // KMK <--
            }
        }
        if (removed.isFailure) return@withIOContext false

        if (!journal.finish(checkpoint)) return@withIOContext false
        runBridgeCatching { reconcileBridgeForPrimary(keepMangaId) }

        cachedDuplicatesList = cachedDuplicatesList?.filterNot {
            it.pair.firstMangaId == dropMangaId || it.pair.secondMangaId == dropMangaId
        }
        true
    }

    private val smartAheadMutex = Mutex()

    suspend fun runSmartAheadDownloads(
        context: Context,
        ignoreConstraints: Boolean = false,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Pair<Int, Int> = smartAheadMutex.withLock {
        runSmartAheadLocked(context, ignoreConstraints, preferenceStore)
    }

    private suspend fun runSmartAheadLocked(
        context: Context,
        ignoreConstraints: Boolean,
        preferenceStore: PreferenceStore,
    ): Pair<Int, Int> = withIOContext {
        val enabled = preferenceStore.getBoolean(SmartAheadDownloadPlanner.ENABLED_PREF_KEY, false).get()
        if (!ignoreConstraints && !enabled) return@withIOContext 0 to 0

        val wifiOnly = preferenceStore.getBoolean(SmartAheadDownloadPlanner.WIFI_ONLY_PREF_KEY, true).get()
        val minBattery = preferenceStore.getInt(SmartAheadDownloadPlanner.MIN_BATTERY_PREF_KEY, 30).get()
        val aheadCount = preferenceStore.getInt(SmartAheadDownloadPlanner.AHEAD_COUNT_PREF_KEY, 2).get()
        val activeDays = preferenceStore.getInt(SmartAheadDownloadPlanner.ACTIVE_WINDOW_DAYS_PREF_KEY, 5).get()
        val cleanupRead = preferenceStore.getBoolean(SmartAheadDownloadPlanner.CLEANUP_READ_PREF_KEY, true).get()

        fun constraintsMet(): Boolean {
            if (ignoreConstraints) return true
            if (!preferenceStore.getBoolean(SmartAheadDownloadPlanner.ENABLED_PREF_KEY, false).get()) return false
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val batteryPct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val onWifi = runCatching { context.isConnectedToWifi() }.getOrDefault(false)
            return SmartAheadDownloadPlanner.canRunNow(onWifi, batteryPct, wifiOnly, minBattery)
        }
        if (!constraintsMet()) return@withIOContext 0 to 0

        val activeIds = SmartAheadDownloadPlanner.getActiveMangaIds(activeDays)
        if (activeIds.isEmpty()) return@withIOContext 0 to 0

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
            if (!constraintsMet()) break
            val manga = lib.manga
            val source = sourceManager.get(manga.source) ?: continue
            val chapters = runBridgeCatching { getChapters.await(manga.id, applyFilter = false) }
                .getOrNull() ?: continue
            // Source order preserves season resets, special chapters and split editions.
            val orderedChapters = chapters.sortedByDescending { it.sourceOrder }
            if (orderedChapters.isEmpty()) continue

            val byId = orderedChapters.associateBy { it.id }
            val items = orderedChapters.map { ch ->
                SmartAheadChapterItem(
                    chapterId = ch.id,
                    chapterNumber = ch.chapterNumber,
                    chapterName = ch.name,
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

            if (!constraintsMet()) break
            if (plan.chapterIdsToDelete.isNotEmpty()) {
                val toDel = plan.chapterIdsToDelete.mapNotNull { byId[it] }
                if (toDel.isNotEmpty()) {
                    downloadManager.deleteChapters(toDel, manga, source, ignoreCategoryExclusion = false)
                    SmartAheadDownloadPlanner.unmarkAutoDownloaded(toDel.map { it.id })
                    deletedCount += toDel.size
                }
            }

            if (!constraintsMet()) break
            if (plan.chapterIdsToDownload.isNotEmpty()) {
                val toDl = plan.chapterIdsToDownload.mapNotNull { byId[it] }
                    .filter { downloadManager.getQueuedDownloadOrNull(it.id) == null }
                if (toDl.isNotEmpty()) {
                    downloadManager.downloadSmartAheadChapters(manga, toDl)
                    queuedCount += toDl.count { downloadManager.getQueuedDownloadOrNull(it.id) != null }
                }
            }
        }

        queuedCount to deletedCount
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
        val currentCats = runBridgeCatching { getCategories.await(manga.id) }
            .getOrNull()?.filterNot(Category::isSystemCategory) ?: return false
        // Recheck below before writing.
        val existingCats = currentCats
            .filterNot(Category::isSystemCategory)
        if (existingCats.isNotEmpty()) return false

        val allCategories = runBridgeCatching { getCategories.await() }
            .getOrNull() ?: return false
        val validCategories = allCategories
            .filterNot(Category::isSystemCategory)
        val autoCatIds = evaluateSilentAddCategories(manga, validCategories, preferenceStore) ?: return false
        if (autoCatIds.isEmpty()) return false

        val live = Injekt.get<GetManga>().await(manga.id) ?: return false
        if (!live.favorite || live.source != manga.source || live.url != manga.url ||
            live.genre != manga.genre || live.status != manga.status || live.title != manga.title
        ) {
            return false
        }
        if (getCategories.await(manga.id).any { !it.isSystemCategory }) return false
        if (manga.id in TakimiCategoryRuleEngine.manualLockedIds.value || TakimiLibraryAudit.isFrozen(manga.id)) return false
        return Injekt.get<SetMangaCategories>().awaitIfUnchanged(manga.id, manga.source, manga.url, emptySet(), autoCatIds)
    }

    private inline fun <T> runBridgeCatching(block: () -> T): Result<T> =
        runCatching(block).onFailure { if (it is CancellationException || it !is Exception) throw it }

    // Only local validation and persistence may run under the migration lock.
    private suspend fun uniqueLiveManga(expected: Manga): Manga? {
        val getManga = Injekt.get<GetManga>()
        val live = getManga.awaitStrict(expected.id) ?: return null
        if (live.source != expected.source || live.url != expected.url || live.favorite != expected.favorite) return null
        return live.takeIf { getManga.awaitAllExact(it.url, it.source).singleOrNull()?.id == it.id }
    }

    private suspend fun verifyReaderDestination(
        donorId: Long,
        sourceId: Long,
        donorUrl: String,
        chapter: tachiyomi.domain.chapter.model.Chapter,
        // KMK -->
        requireUnread: Boolean = false,
        // KMK <--
    ): Boolean = withIOContext {
        runBridgeCatching {
            val saved = Injekt.get<tachiyomi.domain.chapter.interactor.GetChapter>().awaitStrict(chapter.id)
            val donor = Injekt.get<GetManga>().awaitStrict(donorId)
            saved != null && saved.mangaId == donorId && saved.url == chapter.url &&
                // KMK --> The target can be marked read or reassigned while another source responds.
                saved.name == chapter.name && saved.chapterNumber == chapter.chapterNumber &&
                saved.scanlator == chapter.scanlator && (!requireUnread || !saved.read) &&
                // KMK <--
                donor != null && donor.source == sourceId && donor.url == donorUrl &&
                uniqueLiveManga(donor) != null
        }.getOrDefault(false)
    }

    // KMK --> Validate all new bridges before publishing them, including repairs of an existing donor.
    private fun Context.canStartBridge(): Boolean {
        var base: Context = this
        while (base is ContextWrapper) {
            if (base is Activity) return !base.isFinishing && !base.isDestroyed
            base = base.baseContext ?: return false
        }
        return true
    }

    /** Record only extension failures. A local DB error must not put a source on cooldown. */
    internal suspend fun refreshBridgeChapters(
        source: Source,
        donor: Manga,
        onSourceFailure: (Exception) -> Unit = {},
    ) {
        check(source.id == donor.source)
        SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.USER_ACTION) {
            check(Injekt.get<SourceManager>().get(source.id) === source)
            Injekt.get<UpdateMangaFromRemote>().probeDonorChapters(
                source,
                donor,
                onSourceFailure = { failure ->
                    onSourceFailure(failure)
                    SourceRateLimiter.onRequestFailure(source.id, SourceFailureSignal.from(failure), SourceRequestPriority.USER_ACTION)
                },
            ).getOrThrow()
        }
    }

    private fun replacementSourceCurrent(source: Source): Boolean =
        Injekt.get<SourceManager>().get(source.id) === source &&
            source.id.toString() !in Injekt.get<SourcePreferences>().disabledSources().get() &&
            source.id.toString() !in Injekt.get<PreferenceStore>().getStringSet(SourceRadar.IGNORED_SOURCES_PREF_KEY, emptySet()).get() &&
            SourceRateLimiter.remainingCooldownMillis(source.id) <= 0L && !RadarSourceHealth.shouldSkipInBatch(source.id)

    private suspend fun <T> readerProbe(source: HttpSource, request: suspend () -> T): T =
        SourceRateLimiter.withPermitOrDefer(source.id, SourceRequestPriority.READER) {
            check(replacementSourceCurrent(source))
            try {
                LibraryCallCancellation.duringFetch(block = request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                SourceRateLimiter.onRequestFailure(source.id, SourceFailureSignal.from(e), SourceRequestPriority.READER)
                throw e
            }.also { check(replacementSourceCurrent(source)) }
        }

    internal suspend fun canOpenReplacement(donor: Manga, chapter: Chapter, source: Source): Boolean {
        if (donor.source != source.id || donor.id != chapter.mangaId || chapter.id <= 0 || chapter.url.isBlank() ||
            !replacementSourceCurrent(source)
        ) {
            return false
        }
        val readable = runBridgeCatching {
            val download = Injekt.get<DownloadManager>().findChapterForReading(donor, chapter, source)
            when {
                // The reader prefers this path even if empty. Do not bind a bridge to an empty directory or corrupt CBZ.
                download != null -> bridgeDownloadReadable(download, Injekt.get<android.app.Application>())
                source !is HttpSource -> false
                else -> withTimeoutOrNull(8_000L) {
                    Injekt.get<ChapterCache>().verifyReplacement(
                        chapter,
                        resolveByIndex = { page -> readerProbe(source) { source.getImageUrl(page) } },
                    ) {
                        readerProbe(source) { source.getPageList(chapter.toSChapter()) }
                    }
                } ?: false
            }
        }.getOrDefault(false)
        currentCoroutineContext().ensureActive()
        return readable && replacementSourceCurrent(source)
    }
    // KMK <--

    suspend fun openBridgeNextChapter(
        context: Context,
        primaryMangaId: Long,
        bridgeSourceId: Long,
        bridgeUrl: String,
        bridgeTitle: String,
        bridgeThumbnailUrl: String?,
        bridgeSourceName: String,
        afterChapterNumber: Double,
        beforeChapterNumber: Double? = null,
    ): Boolean {
        if (bridgeUrl.isBlank() || !afterChapterNumber.isFinite()) return false
        if (beforeChapterNumber != null && (!beforeChapterNumber.isFinite() || beforeChapterNumber <= afterChapterNumber)) return false
        val expectedBridge = if (primaryMangaId > 0L) {
            TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId)
        } else {
            null
        }
        val primary = if (primaryMangaId > 0L) {
            withIOContext { runBridgeCatching { Injekt.get<GetManga>().awaitStrict(primaryMangaId) }.getOrNull() }
                ?: return false
        } else {
            null
        }
        val donorManga = withIOContext {
            runBridgeCatching {
                if (Injekt.get<GetManga>().awaitAllExact(bridgeUrl, bridgeSourceId).size > 1) return@runBridgeCatching null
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

        if (donorManga.source != bridgeSourceId || donorManga.url != bridgeUrl) return false
        // Do not replace the current bridge merely because a search card exists.
        // First establish that a chapter in the requested interval can actually be opened.
        val prepared = withIOContext {
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            // KMK --> Recheck the saved card, which may have been cached or reassigned.
            val bridgeSource = Injekt.get<SourceManager>().get(bridgeSourceId) ?: return@withIOContext null
            if (primary != null) {
                val radar = SourceRadar(Injekt.get<PreferenceStore>(), Injekt.get<SourcePreferences>(), Injekt.get<SourceManager>())
                val verified = runBridgeCatching {
                    radar.verifyReplacementIdentity(primary, bridgeSourceId, bridgeUrl, bridgeTitle)
                }.getOrDefault(false)
                if (!verified || !replacementSourceCurrent(bridgeSource)) return@withIOContext null
            }
            // KMK <--
            val boundary = if (beforeChapterNumber != null) {
                afterChapterNumber
            } else {
                maxOf(afterChapterNumber, expectedBridge?.maxBridgedChapter ?: -1.0)
            }
            fun eligible(chapter: tachiyomi.domain.chapter.model.Chapter): Boolean =
                chapter.mangaId == donorManga.id && chapter.id > 0L && chapter.url.isNotBlank() &&
                    // KMK -->
                    RadarChapterPolicy.isNumericChapter(ChapterIdentity.identify(chapter.name, chapter.chapterNumber), chapter.chapterNumber, allowDefaultVolume = true) &&
                    // KMK <--
                    chapter.chapterNumber > boundary + 0.001 &&
                    (beforeChapterNumber == null || chapter.chapterNumber < beforeChapterNumber - 0.001)
            var chapters = runBridgeCatching { getChapters.awaitStrict(donorManga.id, applyFilter = false) }.getOrNull()
                ?: return@withIOContext null
            // KMK --> A failed refresh is not evidence that an old, already-read chapter is a working replacement.
            if (chapters.none { eligible(it) && !it.read }) {
                if (!replacementSourceCurrent(bridgeSource)) return@withIOContext null
                if (runBridgeCatching { refreshBridgeChapters(bridgeSource, donorManga) }.isFailure) return@withIOContext null
                chapters = runBridgeCatching { getChapters.awaitStrict(donorManga.id, applyFilter = false) }.getOrNull()
                    ?: return@withIOContext null
            }
            // KMK <--
            if (!RadarChapterPolicy.supportsNumericRange(chapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) })) {
                return@withIOContext null
            }
            val next = chapters.filter { eligible(it) && !it.read }.minByOrNull { it.chapterNumber }
                ?: chapters.filter(::eligible).minByOrNull { it.chapterNumber }
                ?: return@withIOContext null
            // KMK -->
            if (!canOpenReplacement(donorManga, next, bridgeSource)) return@withIOContext null
            if (!withUIContext { context.canStartBridge() }) return@withIOContext null
            // KMK <--
            mihon.domain.migration.usecases.MigrateMangaUseCase.migrationLock.withLock {
                if (!mihon.domain.migration.usecases.TakimiMigrationJournal.permitsBridgeChange(
                        primaryMangaId,
                        donorManga.id,
                        expectedBridge?.bridgeMangaId ?: -1L,
                    )
                ) {
                    return@withLock null
                }
                if (runBridgeCatching { uniqueLiveManga(donorManga) }.getOrNull() == null) return@withLock null
                if (primary != null && runBridgeCatching { uniqueLiveManga(primary) }.getOrNull() == null) return@withLock null
                if (getChapters.awaitStrict(donorManga.id, applyFilter = false) != chapters) return@withLock null
                if (!replacementSourceCurrent(bridgeSource)) return@withLock null
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (primaryMangaId > 0L && !TakimiChapterBridgeStore.registerBridge(
                        primaryMangaId = primaryMangaId,
                        bridgeMangaId = donorManga.id,
                        bridgeSourceId = bridgeSourceId,
                        bridgeSourceName = bridgeSourceName,
                        bridgeUrl = bridgeUrl,
                        initialReadChapter = if (beforeChapterNumber == null) afterChapterNumber else -1.0,
                        expectedExisting = expectedBridge,
                        requireExpectedExisting = true,
                    )
                ) {
                    return@withLock null
                }
                next
            }
        } ?: return false
        if (!verifyReaderDestination(donorManga.id, bridgeSourceId, bridgeUrl, prepared)) return false
        return withUIContext {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val liveLink = TakimiChapterBridgeStore.getLinkForPrimary(primaryMangaId)
            if (primaryMangaId > 0L && (
                    liveLink?.bridgeMangaId != donorManga.id ||
                        liveLink.bridgeSourceId != bridgeSourceId || liveLink.bridgeUrl != bridgeUrl
                    )
            ) {
                return@withUIContext false
            }
            // KMK -->
            if (!context.canStartBridge()) return@withUIContext false
            // KMK <--
            context.startActivity(ReaderActivity.newIntent(context, donorManga.id, prepared.id))
            true
        }
    }

    suspend fun openNextChapterViaBridgeLink(
        context: Context,
        link: ChapterBridgeLink,
        afterChapterNumber: Double = link.maxBridgedChapter,
        beforeChapterNumber: Double? = null,
        // KMK -->
        requireUnread: Boolean = false,
        canOpen: () -> Boolean = { true },
        // KMK <--
    ): Boolean {
        if (!afterChapterNumber.isFinite() || (
                beforeChapterNumber != null &&
                    (!beforeChapterNumber.isFinite() || beforeChapterNumber <= afterChapterNumber)
                )
        ) {
            return false
        }
        fun inRequestedRange(chapter: tachiyomi.domain.chapter.model.Chapter): Boolean =
            chapter.id > 0L && chapter.url.isNotBlank() &&
                // KMK -->
                RadarChapterPolicy.isNumericChapter(ChapterIdentity.identify(chapter.name, chapter.chapterNumber), chapter.chapterNumber, allowDefaultVolume = true) &&
                // KMK <--
                chapter.chapterNumber > afterChapterNumber + 0.001 &&
                (beforeChapterNumber == null || chapter.chapterNumber < beforeChapterNumber - 0.001)

        val openTarget = withIOContext {
            val getManga = Injekt.get<GetManga>()
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val sourceManager = Injekt.get<SourceManager>()

            fun pickNextChapter(
                list: List<tachiyomi.domain.chapter.model.Chapter>,
            ): tachiyomi.domain.chapter.model.Chapter? {
                if (!RadarChapterPolicy.supportsNumericRange(list.map { ChapterIdentity.identify(it.name, it.chapterNumber) })) return null
                // KMK --> A manual bridge can revisit an old chapter. Marathon must skip it.
                val unread = list.filter { inRequestedRange(it) && !it.read }.minByOrNull { it.chapterNumber }
                if (requireUnread || unread != null) return unread
                return list.filter { inRequestedRange(it) }.minByOrNull { it.chapterNumber }
                // KMK <--
            }

            if (link.primaryMangaId > 0L &&
                TakimiChapterBridgeStore.getLinkForPrimary(link.primaryMangaId) != link
            ) {
                return@withIOContext null
            }
            val donor = runBridgeCatching { getManga.awaitStrict(link.bridgeMangaId) }.getOrNull()
                ?: return@withIOContext null
            if (donor.source != link.bridgeSourceId || donor.url != link.bridgeUrl) {
                return@withIOContext null
            }
            var chapters = runBridgeCatching { getChapters.awaitStrict(donor.id, applyFilter = false) }.getOrNull()
                ?: return@withIOContext null

            var donorFetchError: Throwable? = null
            var extensionFetchError: Throwable? = null
            // KMK --> Keep the exact extension that produced the evidence, including a missing extension.
            val probedSource = sourceManager.get(donor.source)
            fun paused(id: Long) = SourceRateLimiter.remainingCooldownMillis(id) > 0L ||
                eu.kanade.tachiyomi.ui.manga.RadarSourceHealth.shouldSkipInBatch(id)
            // KMK <--
            var donorSourceMissing = false
            val repairPreferences = Injekt.get<PreferenceStore>()
            var repairCategory: RadarErrorCategory? = null
            var repairLease: eu.kanade.tachiyomi.ui.manga.RepairEvidence.Lease? = null

            val hasCandidate = RadarChapterPolicy.supportsNumericRange(chapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) }) &&
                chapters.any { inRequestedRange(it) && !it.read }
            if (!hasCandidate) {
                // A competing request is not another independent observation.
                val probe = SourceRadar.startRepairProbe(donor.id, donor.source, donor.url)
                    ?: return@withIOContext null
                try {
                    val source = probedSource
                    if (source == null) {
                        donorSourceMissing = true
                    } else {
                        // KMK -->
                        val fetchRes = runBridgeCatching {
                            refreshBridgeChapters(source, donor) { extensionFetchError = it }
                        }
                        // KMK <--
                        donorFetchError = fetchRes.exceptionOrNull()
                        chapters = runBridgeCatching { getChapters.awaitStrict(donor.id, applyFilter = false) }.getOrNull()
                            ?: return@withIOContext null
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (uniqueLiveManga(donor) == null ||
                        (link.primaryMangaId > 0L && TakimiChapterBridgeStore.getLinkForPrimary(link.primaryMangaId) != link)
                    ) {
                        return@withIOContext null
                    }
                    val automaticEnabled = repairPreferences.getBoolean(SourceRadar.AUTO_SCAN_PREF_KEY, true).get()
                    val ignored = repairPreferences.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet()).get()
                    repairCategory = eu.kanade.tachiyomi.ui.manga.AutomaticRepairPolicy.category(
                        error = extensionFetchError,
                        sourceMissing = donorSourceMissing,
                        coolingDown = paused(link.bridgeSourceId) || sourceManager.get(donor.source) !== probedSource,
                    ).takeIf {
                        automaticEnabled && link.primaryMangaId > 0L &&
                            link.primaryMangaId.toString() !in ignored &&
                            link.bridgeMangaId.toString() !in ignored &&
                            pickNextChapter(chapters) == null
                    }
                    repairLease = SourceRadar.completeRepairProbe(probe, repairCategory)
                } finally {
                    SourceRadar.abandonRepairProbe(probe)
                }
            }

            val existingNext = pickNextChapter(chapters)
            if (existingNext != null) {
                if (uniqueLiveManga(donor) == null ||
                    (link.primaryMangaId > 0L && TakimiChapterBridgeStore.getLinkForPrimary(link.primaryMangaId) != link)
                ) {
                    return@withIOContext null
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                return@withIOContext Triple(donor.id, existingNext, link)
            }

            val acquiredLease = repairLease
            if (acquiredLease != null) {
                try {
                    withUIContext {
                        context.toast("Мост: чиню донора (${link.bridgeSourceName})...")
                    }
                    val primaryManga = if (link.primaryMangaId > 0L) {
                        runBridgeCatching { getManga.awaitStrict(link.primaryMangaId) }.getOrNull()
                            ?: return@withIOContext null
                    } else {
                        null
                    }
                    val brokenUrl = donor.url.ifBlank { link.bridgeUrl }
                    val probeManga = when {
                        primaryManga != null -> primaryManga.copy(
                            source = link.bridgeSourceId,
                            url = brokenUrl,
                        )
                        else -> donor
                    }

                    if (probeManga != null) {
                        val trySameFirst = repairCategory == RadarErrorCategory.URL_OR_404
                        val refChapters = if (chapters.isNotEmpty()) {
                            chapters
                        } else if (primaryManga != null) {
                            runBridgeCatching { getChapters.awaitStrict(primaryManga.id, applyFilter = false) }.getOrNull()
                                ?: return@withIOContext null
                        } else {
                            emptyList()
                        }
                        val candidate = runBridgeCatching {
                            SourceRadar(
                                preferenceStore = Injekt.get<PreferenceStore>(),
                                sourcePreferences = Injekt.get<SourcePreferences>(),
                                sourceManager = sourceManager,
                            ).findRepairCandidate(
                                manga = probeManga,
                                localChapters = refChapters,
                                trySameSourceFirst = trySameFirst,
                                // KMK --> Do not accept another broken link, or loop back to the primary.
                                requestedChapter = ChapterIdentity.identify("", afterChapterNumber + 1.0),
                                excludedManga = primaryManga,
                                // KMK <--
                            )
                        }.getOrNull()

                        val validReplacement = candidate != null &&
                            candidate.remoteUrl.isNotBlank() &&
                            !(candidate.sourceId == link.bridgeSourceId && candidate.remoteUrl == brokenUrl) &&
                            !(primaryManga != null && candidate.sourceId == primaryManga.source && candidate.remoteUrl == primaryManga.url)

                        if (validReplacement && candidate != null) {
                            // KMK --> A scan may have waited on multiple sources, or the user may have changed the bridge.
                            if (!SourceRadar.isAutomaticRepairCurrent(acquiredLease) ||
                                TakimiChapterBridgeStore.getLinkForPrimary(link.primaryMangaId) != link ||
                                sourceManager.get(donor.source) !== probedSource || paused(donor.source) || paused(candidate.sourceId)
                            ) {
                                return@withIOContext null
                            }
                            val candidateSource = sourceManager.get(candidate.sourceId) ?: return@withIOContext null
                            // KMK <--
                            val repairedDonor = runBridgeCatching {
                                if (getManga.awaitAllExact(candidate.remoteUrl, candidate.sourceId).size > 1) return@runBridgeCatching null
                                Injekt.get<NetworkToLocalManga>().invoke(
                                    manga = Manga.create().copy(
                                        source = candidate.sourceId,
                                        url = candidate.remoteUrl,
                                        ogTitle = candidate.remoteTitle,
                                        ogThumbnailUrl = candidate.remoteThumbnailUrl,
                                    ),
                                    updateInfo = false,
                                )
                            }.getOrNull()

                            if (repairedDonor != null && repairedDonor.id != link.primaryMangaId) {
                                val repairedSource = sourceManager.get(repairedDonor.source)
                                if (repairedSource != null && repairedSource === candidateSource) {
                                    // KMK -->
                                    val refreshed = runBridgeCatching {
                                        LibraryUpdateJob.withRadarNetworkAccess(automatic = false) {
                                            refreshBridgeChapters(repairedSource, repairedDonor)
                                        }
                                    }
                                    // KMK <--
                                    if (refreshed.isFailure) return@withIOContext null
                                } else {
                                    return@withIOContext null
                                }
                                val repairedChapters = runBridgeCatching {
                                    getChapters.awaitStrict(repairedDonor.id, applyFilter = false)
                                }.getOrNull() ?: return@withIOContext null
                                val referenceChapters = if (chapters.isNotEmpty()) chapters else refChapters
                                val referenceKeys = referenceChapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) }
                                val replacementKeys = repairedChapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) }
                                val nextNumber = eu.kanade.tachiyomi.ui.manga.RadarChapterPolicy.nextNumber(
                                    referenceKeys,
                                    replacementKeys,
                                    afterChapterNumber,
                                    beforeChapterNumber,
                                ) ?: return@withIOContext null
                                val repairedNext = pickNextChapter(repairedChapters)?.takeIf {
                                    it.chapterNumber == nextNumber.toDouble() &&
                                        ChapterIdentity.identify(it.name, it.chapterNumber).kind == ChapterIdentity.Kind.WHOLE
                                }
                                if (repairedNext != null) {
                                    if (repairedDonor.source != candidate.sourceId || repairedDonor.url != candidate.remoteUrl) {
                                        return@withIOContext null
                                    }
                                    // KMK -->
                                    if (!canOpenReplacement(repairedDonor, repairedNext, candidateSource)) return@withIOContext null
                                    if (!withUIContext { context.canStartBridge() && canOpen() }) return@withIOContext null
                                    // KMK <--
                                    val committed = mihon.domain.migration.usecases.MigrateMangaUseCase.migrationLock.withLock {
                                        if (!mihon.domain.migration.usecases.TakimiMigrationJournal.permitsBridgeChange(
                                                link.primaryMangaId,
                                                donor.id,
                                                repairedDonor.id,
                                            )
                                        ) {
                                            return@withLock false
                                        }
                                        if (primaryManga == null || !primaryManga.favorite ||
                                            runBridgeCatching { uniqueLiveManga(primaryManga) }.getOrNull() == null ||
                                            runBridgeCatching { uniqueLiveManga(donor) }.getOrNull() == null ||
                                            runBridgeCatching { uniqueLiveManga(repairedDonor) }.getOrNull() == null
                                        ) {
                                            return@withLock false
                                        }
                                        if (getChapters.awaitStrict(repairedDonor.id, applyFilter = false) != repairedChapters ||
                                            getChapters.awaitStrict(donor.id, applyFilter = false) != chapters ||
                                            (chapters.isEmpty() && getChapters.awaitStrict(primaryManga.id, applyFilter = false) != refChapters)
                                        ) {
                                            return@withLock false
                                        }
                                        val liveIgnored = repairPreferences.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet()).get()
                                        if (!repairPreferences.getBoolean(SourceRadar.AUTO_SCAN_PREF_KEY, true).get() ||
                                            link.primaryMangaId.toString() in liveIgnored || link.bridgeMangaId.toString() in liveIgnored ||
                                            candidate.sourceId.toString() in repairPreferences.getStringSet(SourceRadar.IGNORED_SOURCES_PREF_KEY, emptySet()).get() ||
                                            candidate.sourceId.toString() in Injekt.get<SourcePreferences>().disabledSources().get() ||
                                            repairedDonor.id.toString() in liveIgnored ||
                                            sourceManager.get(candidate.sourceId) !== candidateSource ||
                                            sourceManager.get(donor.source) !== probedSource ||
                                            paused(donor.source) || paused(candidate.sourceId)
                                        ) {
                                            return@withLock false
                                        }
                                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                        SourceRadar.commitAutomaticRepair(acquiredLease) {
                                            TakimiChapterBridgeStore.registerBridge(
                                                primaryMangaId = link.primaryMangaId,
                                                bridgeMangaId = repairedDonor.id,
                                                bridgeSourceId = candidate.sourceId,
                                                bridgeSourceName = candidate.sourceName,
                                                bridgeUrl = candidate.remoteUrl,
                                                initialReadChapter = link.maxBridgedChapter,
                                                expectedExisting = link,
                                                requireExpectedExisting = true,
                                            )
                                        }
                                    }
                                    if (!committed) return@withIOContext null
                                    val registered = TakimiChapterBridgeStore.getLinkForPrimary(link.primaryMangaId)
                                    if (registered?.bridgeMangaId != repairedDonor.id ||
                                        registered.bridgeSourceId != candidate.sourceId ||
                                        registered.bridgeUrl != candidate.remoteUrl
                                    ) {
                                        return@withIOContext null
                                    }
                                    withUIContext {
                                        context.toast("Мост: донор починен → ${candidate.sourceName}")
                                    }
                                    return@withIOContext Triple(repairedDonor.id, repairedNext, registered)
                                }
                            }
                        }
                    }
                } finally {
                    SourceRadar.finishAutomaticRepair(acquiredLease)
                }
            }

            if (donorFetchError != null || donorSourceMissing) {
                val shortErr = if (donorSourceMissing) {
                    "источник не найден"
                } else {
                    "не удалось обновить главы"
                }
                withUIContext {
                    context.toast("Донор Моста (${link.bridgeSourceName}) недоступен: $shortErr")
                }
            }
            null
        } ?: return false

        val (effectiveDonorId, targetChapter, expectedLink) = openTarget
        // KMK -->
        if (!verifyReaderDestination(effectiveDonorId, expectedLink.bridgeSourceId, expectedLink.bridgeUrl, targetChapter, requireUnread)) return false
        // KMK <--
        return withUIContext {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (expectedLink.primaryMangaId > 0L &&
                TakimiChapterBridgeStore.getLinkForPrimary(expectedLink.primaryMangaId) != expectedLink
            ) {
                return@withUIContext false
            }
            // KMK -->
            if (!context.canStartBridge() || !canOpen() || (requireUnread && targetChapter.read)) return@withUIContext false
            // KMK <--
            context.startActivity(ReaderActivity.newIntent(context, effectiveDonorId, targetChapter.id))
            true
        }
    }

    // =========================================================================
    // TakimiSU v2.6a: Авто-перехват битого источника из читалки + Марафон
    // =========================================================================

    data class EveningMarathonSuggestion(
        val mangaId: Long,
        val title: String,
        val unreadCount: Int,
        val estimatedMinutes: Int,
        val chaptersForSlot: Int,
        val hasStarted: Boolean,
    )

    suspend fun interceptAndOpenChapterOnAlternativeSource(
        context: Context,
        mangaId: Long,
        chapterId: Long,
    ): Boolean {
        if (mangaId <= 0L) return false
        val openTarget = withIOContext {
            val getManga = Injekt.get<GetManga>()
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val sourceManager = Injekt.get<SourceManager>()

            val currentManga = runBridgeCatching { getManga.awaitStrict(mangaId) }.getOrNull()
                ?: return@withIOContext null
            val currentChapters = runBridgeCatching {
                getChapters.awaitStrict(mangaId, applyFilter = false)
            }.getOrNull() ?: return@withIOContext null
            val brokenChapter = currentChapters.firstOrNull { it.id == chapterId }
                ?: return@withIOContext null
            val targetChNum = brokenChapter.chapterNumber
            if (!brokenChapter.isRecognizedNumber || !targetChNum.isFinite() || targetChNum < 0.0) {
                return@withIOContext null
            }
            // KMK --> Donor requests have their own cooldown. Never probe a paused original.
            val requestedKey = ChapterIdentity.identify(brokenChapter.name, brokenChapter.chapterNumber)
            if (!RadarChapterPolicy.isNumericChapter(requestedKey, targetChNum, allowDefaultVolume = true)) return@withIOContext null
            if (requestedKey.volume == 1 && !RadarChapterPolicy.supportsNumericRange(
                    currentChapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) },
                )
            ) {
                return@withIOContext null
            }
            // KMK <--

            // Если это донор существующего Моста — ищем по метаданным основного тайтла
            val existingBridgeAsDonor = TakimiChapterBridgeStore.getLinkForBridge(mangaId)
            val primaryManga = if (existingBridgeAsDonor != null) {
                runBridgeCatching { getManga.awaitStrict(existingBridgeAsDonor.primaryMangaId) }.getOrNull()
                    ?: return@withIOContext null
            } else {
                currentManga
            }
            val effectivePrimaryId = primaryManga.id
            // Capture the bridge before network lookup; even absence is an expected state.
            val expectedBridge = TakimiChapterBridgeStore.getLinkForPrimary(effectivePrimaryId)
            if (existingBridgeAsDonor != null && expectedBridge != existingBridgeAsDonor) {
                return@withIOContext null
            }
            val probeManga = primaryManga.copy(source = currentManga.source, url = currentManga.url)

            val detectedErr = SourceRadar.detectUpdateErrorForManga(currentManga.id)
            // KMK --> A reader request can look for a second URL even without a saved update error.
            val trySame = detectedErr == null || SourceRadar.classifyErrorMessage(detectedErr) == RadarErrorCategory.URL_OR_404 ||
                eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.classify(detectedErr) ==
                eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT
            // KMK <--
            // KMK --> Stop outstanding probes only after a readable donor has been committed
            // or the original entry changed. Rejected pages leave the next candidate eligible.
            var opened: Pair<ChapterBridgeLink, Chapter>? = null
            suspend fun tryCandidate(candidate: RadarRepairCandidate, stillCurrent: () -> Boolean): Boolean {
                if (candidate.remoteUrl.isBlank()) return false
                if (candidate.sourceId == currentManga.source && candidate.remoteUrl == currentManga.url) return false

                val donorManga = runBridgeCatching {
                    if (getManga.awaitAllExact(candidate.remoteUrl, candidate.sourceId).size > 1) return@runBridgeCatching null
                    Injekt.get<NetworkToLocalManga>().invoke(
                        manga = Manga.create().copy(
                            source = candidate.sourceId,
                            url = candidate.remoteUrl,
                            ogTitle = candidate.remoteTitle,
                            ogThumbnailUrl = candidate.remoteThumbnailUrl,
                        ),
                        updateInfo = false,
                    )
                }.getOrNull() ?: return false

                if (donorManga.source != candidate.sourceId || donorManga.url != candidate.remoteUrl) return false
                val donorSource = sourceManager.get(donorManga.source) ?: return false
                if (!stillCurrent() || !replacementSourceCurrent(donorSource) ||
                    TakimiChapterBridgeStore.getLinkForPrimary(donorManga.id) != null ||
                    TakimiChapterBridgeStore.getLinkForBridge(donorManga.id)?.primaryMangaId?.let { it != effectivePrimaryId } == true
                ) {
                    return false
                }
                val refreshed = runBridgeCatching { refreshBridgeChapters(donorSource, donorManga) }
                if (refreshed.isFailure) return false

                val donorChapters = runBridgeCatching {
                    getChapters.awaitStrict(donorManga.id, applyFilter = false)
                }.getOrNull() ?: return false
                if (donorChapters.isEmpty()) return false

                fun coverageItem(chapter: tachiyomi.domain.chapter.model.Chapter) =
                    ChapterCoverage.Item(
                        chapter.id,
                        ChapterIdentity.identify(chapter.name, chapter.chapterNumber),
                        chapter.read,
                    )
                val donorItems = donorChapters.map(::coverageItem)
                if (requestedKey.volume == 1 && !RadarChapterPolicy.supportsNumericRange(donorItems.map { it.key })) return false
                val currentItems = currentChapters.map(::coverageItem)
                val evidence = ChapterCoverage.resolve(coverageItem(brokenChapter), donorItems, currentItems)
                    ?: return false
                val eligible = donorChapters.filter { it.id in evidence.sourceIds }
                val targetDonorChapter = when (evidence.mode) {
                    ChapterCoverage.Mode.EXACT ->
                        eligible
                            .filter { it.chapterNumber == targetChNum }
                            .sortedWith(
                                compareBy<tachiyomi.domain.chapter.model.Chapter> { it.scanlator != brokenChapter.scanlator }
                                    .thenBy { it.read }.thenByDescending { it.sourceOrder },
                            )
                            .firstOrNull()
                    ChapterCoverage.Mode.COMPLETE_PARTS -> {
                        // The reader's navigation uses numeric/source order, so accept only
                        // one complete translation with strictly increasing distinct numbers.
                        val groups = eligible.groupBy { it.scanlator }.values.mapNotNull { versions ->
                            val ordered = versions.sortedBy {
                                ChapterIdentity.identify(it.name, it.chapterNumber).part
                            }
                            if (!ChapterIdentity.completeParts(
                                    requestedKey,
                                    ordered.map {
                                        ChapterIdentity.identify(it.name, it.chapterNumber)
                                    },
                                )
                            ) {
                                return@mapNotNull null
                            }
                            if (ordered.map { ChapterIdentity.identify(it.name, it.chapterNumber).part }.distinct().size != ordered.size ||
                                ordered.zipWithNext().any { (a, b) -> a.chapterNumber >= b.chapterNumber || a.sourceOrder <= b.sourceOrder } ||
                                ordered.any { !it.chapterNumber.isFinite() || it.chapterNumber < targetChNum || it.chapterNumber >= targetChNum + 1.0 }
                            ) {
                                return@mapNotNull null
                            }
                            ordered
                        }
                        // Avoid jumping over the beginning merely because a later part is unread.
                        groups.sortedByDescending { it.first().scanlator == brokenChapter.scanlator }
                            .firstOrNull()?.firstOrNull()
                    }
                    ChapterCoverage.Mode.WHOLE_COVERS_PART -> null
                } ?: return false

                // KMK --> A catalog hit can have a chapter but no pages. Do not replace a working bridge with it.
                if (!stillCurrent() || !canOpenReplacement(donorManga, targetDonorChapter, donorSource)) return false
                if (!withUIContext { context.canStartBridge() }) return true
                // KMK <--
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val committed = mihon.domain.migration.usecases.MigrateMangaUseCase.migrationLock.withLock {
                    if (!mihon.domain.migration.usecases.TakimiMigrationJournal.permitsBridgeChange(
                            effectivePrimaryId,
                            currentManga.id,
                            donorManga.id,
                            expectedBridge?.bridgeMangaId ?: -1L,
                        )
                    ) {
                        return@withLock false
                    }
                    if (runBridgeCatching { uniqueLiveManga(currentManga) }.getOrNull() == null ||
                        runBridgeCatching { uniqueLiveManga(primaryManga) }.getOrNull() == null ||
                        runBridgeCatching { uniqueLiveManga(donorManga) }.getOrNull() == null ||
                        TakimiChapterBridgeStore.getLinkForBridge(mangaId) != existingBridgeAsDonor ||
                        TakimiChapterBridgeStore.getLinkForPrimary(effectivePrimaryId) != expectedBridge
                    ) {
                        return@withLock false
                    }
                    if (getChapters.awaitStrict(currentManga.id, applyFilter = false) != currentChapters ||
                        getChapters.awaitStrict(donorManga.id, applyFilter = false) != donorChapters
                    ) {
                        return@withLock false
                    }
                    if (!stillCurrent() || effectivePrimaryId <= 0L || effectivePrimaryId == donorManga.id || !replacementSourceCurrent(donorSource)) return@withLock false
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val cursorPos = if (targetChNum > 0.0) (targetChNum - 1.0).coerceAtLeast(0.0) else 0.0
                    TakimiChapterBridgeStore.registerBridge(
                        primaryMangaId = effectivePrimaryId,
                        bridgeMangaId = donorManga.id,
                        bridgeSourceId = candidate.sourceId,
                        bridgeSourceName = candidate.sourceName,
                        bridgeUrl = candidate.remoteUrl,
                        initialReadChapter = cursorPos,
                        expectedExisting = expectedBridge,
                        requireExpectedExisting = true,
                    )
                }
                if (!committed) return true
                val registered = TakimiChapterBridgeStore.getLinkForPrimary(effectivePrimaryId)
                if (registered == null || registered.bridgeMangaId != donorManga.id ||
                    registered.bridgeSourceId != candidate.sourceId || registered.bridgeUrl != candidate.remoteUrl
                ) {
                    return true
                }
                opened = registered to targetDonorChapter
                return true
            }
            runBridgeCatching {
                SourceRadar(
                    preferenceStore = Injekt.get<PreferenceStore>(),
                    sourcePreferences = Injekt.get<SourcePreferences>(),
                    sourceManager = sourceManager,
                ).findRepairCandidates(
                    manga = probeManga,
                    localChapters = currentChapters,
                    trySameSourceFirst = trySame,
                    maxCandidates = 4,
                    automatic = false,
                    // KMK -->
                    requestedChapter = requestedKey,
                    excludedManga = primaryManga,
                    onReaderCandidate = ::tryCandidate,
                    // KMK <--
                )
            }.getOrNull()

            opened
            // KMK <--
        } ?: return false

        val (registered, chapter) = openTarget
        val donorId = registered.bridgeMangaId
        val donorChapterId = chapter.id
        val donorSourceName = registered.bridgeSourceName
        if (!verifyReaderDestination(donorId, registered.bridgeSourceId, registered.bridgeUrl, chapter)) return false
        // KMK -->
        var launched = false
        withUIContext {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!context.canStartBridge()) return@withUIContext
            // KMK <--
            if (TakimiChapterBridgeStore.getLinkForPrimary(registered.primaryMangaId) != registered) return@withUIContext
            context.toast("Переход на $donorSourceName")
            context.startActivity(ReaderActivity.newIntent(context, donorId, donorChapterId))
            launched = true
        }
        return launched
    }

    // KMK -->
    internal suspend fun openNextUnreadChapterForManga(
        context: Context,
        mangaId: Long,
        canOpen: () -> Boolean,
    ): Boolean {
        if (mangaId <= 0L || !canOpen()) return false
        val nextChapterId = withIOContext {
            reconcileBridgeReturningMarkedIds(mangaId)
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val chapters = getChapters.awaitStrict(mangaId, applyFilter = true)
                .ifEmpty { getChapters.awaitStrict(mangaId, applyFilter = false) }
            chapters.asSequence().filterNot { it.read }.minWithOrNull(
                compareBy<tachiyomi.domain.chapter.model.Chapter> {
                    if (it.isRecognizedNumber) it.chapterNumber else Double.MAX_VALUE
                }.thenByDescending { it.sourceOrder },
            )?.id
        }
        if (!canOpen()) return false
        if (nextChapterId != null) {
            return withUIContext {
                if (!canOpen()) return@withUIContext false
                context.startActivity(ReaderActivity.newIntent(context, mangaId, nextChapterId))
                true
            }
        }

        val bridge = TakimiChapterBridgeStore.getLinkForPrimary(mangaId) ?: return false
        return openNextChapterViaBridgeLink(context, bridge, requireUnread = true, canOpen = canOpen)
    }
    // KMK <--

    suspend fun buildEveningSuggestions(
        slotMinutes: Int,
    ): Pair<Double, List<EveningMarathonSuggestion>> = withIOContext {
        val library = runCatching { Injekt.get<GetLibraryManga>().await() }.getOrDefault(emptyList())
        val totalDurationMs = runCatching { Injekt.get<GetTotalReadDuration>().await() }.getOrDefault(0L)
        val totalReadChapters = library.sumOf { it.readCount }
        val avgMinPerChapter = if (totalReadChapters >= 10L && totalDurationMs > 60_000L) {
            ((totalDurationMs / 60_000.0) / totalReadChapters.toDouble()).coerceIn(1.5, 12.0)
        } else {
            3.5
        }
        val targetChapters = (slotMinutes.toDouble() / avgMinPerChapter).toInt().coerceAtLeast(1)

        val candidates = library
            .distinctBy { it.manga.id }
            .filter { it.unreadCount > 0L }
            .map { lm ->
                val unread = lm.unreadCount.toInt()
                val estMin = (unread * avgMinPerChapter).toInt().coerceAtLeast(2)
                val fitCount = unread.coerceAtMost(targetChapters)
                EveningMarathonSuggestion(
                    mangaId = lm.manga.id,
                    title = lm.manga.title,
                    unreadCount = unread,
                    estimatedMinutes = estMin,
                    chaptersForSlot = fitCount,
                    hasStarted = lm.hasStarted || lm.readCount > 0L,
                )
            }
            .sortedWith(
                compareByDescending<EveningMarathonSuggestion> { it.estimatedMinutes in (slotMinutes / 3)..(slotMinutes + 15) }
                    .thenByDescending { it.hasStarted }
                    .thenBy { abs(it.estimatedMinutes - slotMinutes) }
                    .thenByDescending { it.unreadCount },
            )
            .take(12)

        avgMinPerChapter to candidates
    }
}
