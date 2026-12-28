package eu.kanade.tachiyomi.ui.library

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.data.backup.restore.PortableRestoreBatch
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.util.TakimiTitleEngine
import tachiyomi.core.common.util.system.LogPrivacy
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class FrozenMangaRecord(
    val mangaId: Long,
    val originalCategoryIds: List<Long>,
    val frozenCategoryId: Long,
    val lastKnownChapterNumber: Double,
    val lastKnownChapterTimestamp: Long,
    val frozenAtMillis: Long = System.currentTimeMillis(),
    val sourceId: Long? = null,
    val mangaUrl: String? = null,
) {
    internal val needsIdentityRepair: Boolean get() = sourceId == null || mangaUrl.isNullOrBlank()

    /** The caller must have checked uniqueness of the actual database identity. */
    internal fun recoverIdentity(actualSource: Long, actualUrl: String, favorite: Boolean, categories: Set<Long>): FrozenMangaRecord? {
        if (!needsIdentityRepair || !FrozenIdentityPolicy.accept(
                sourceId,
                mangaUrl,
                actualSource,
                actualUrl,
                favorite,
                categories == setOf(frozenCategoryId),
            )
        ) {
            return null
        }
        return copy(sourceId = actualSource, mangaUrl = actualUrl)
    }
}

// KMK --> Capture the live owner and exact shelves shown in a review. Never infer a moved title from a local ID.
internal data class FrozenReviewEntry(
    val record: FrozenMangaRecord,
    val title: String,
    val source: Long,
    val url: String,
    val favorite: Boolean,
    val shelves: Set<Long>,
) {
    val repair: FrozenMangaRecord?
        get() = record.recoverIdentity(source, url, favorite, shelves)

    val reviewReason: String
        get() = when {
            repair != null -> "linkable"
            !canDiscard -> "identity_mismatch"
            !favorite -> "not_favorite"
            record.frozenCategoryId !in shelves -> "moved"
            else -> "extra_shelves"
        }

    val canDiscard: Boolean
        get() = record.needsIdentityRepair && (!favorite || shelves != setOf(record.frozenCategoryId)) &&
            FrozenIdentityPolicy.matchesKnownFields(record.sourceId, record.mangaUrl, source, url)
}

/** Count only marks that the portable writer cannot resolve. A linkable mark exports without a local write. */
internal class FrozenReview(pendingCount: Int, owners: List<FrozenReviewEntry>) {
    val entries = owners.filter { it.canDiscard || it.repair != null }
    val unavailable = pendingCount - entries.size
    val omitted = unavailable + entries.count { it.canDiscard }
    // A missing or ambiguous owner also blocks the portable snapshot outside the freeze section.
    val missingOwner = pendingCount != owners.size || owners.any { it.url.isBlank() }

    fun coversOmissions(selectedIds: Set<Long>): Boolean =
        unavailable == 0 && entries.all { !it.canDiscard || it.record.mangaId in selectedIds }
}

internal fun reviewedFrozenState(
    current: Map<Long, FrozenMangaRecord>,
    selected: List<FrozenReviewEntry>,
): Map<Long, FrozenMangaRecord>? {
    if (selected.isEmpty()) return null
    val next = current.toMutableMap()
    for (entry in selected) {
        val record = entry.record
        if (next[record.mangaId] != record || !record.needsIdentityRepair) return null
        if (entry.canDiscard) {
            next.remove(record.mangaId)
        } else {
            next[record.mangaId] = entry.repair ?: return null
        }
    }
    return next
}
// KMK <--

// KMK --> Conflicts belong to a single owner. Publish all compatible changes in one atomic file write.
internal data class FrozenImportResult(val restored: Int = 0, val conflicts: Int = 0, val writeFailed: Int = 0)

internal fun mergeFrozenRecords(
    current: Map<Long, FrozenMangaRecord>,
    exempt: Set<Long>,
    records: List<FrozenMangaRecord>,
    save: (Map<Long, FrozenMangaRecord>) -> Boolean,
): FrozenImportResult {
    val occurrences = records.groupingBy { it.mangaId }.eachCount()
    val merged = current.toMutableMap()
    var unchanged = 0
    var changed = 0
    for (record in records) {
        val id = record.mangaId
        if (id <= 0L || id in exempt || occurrences[id] != 1 || record.frozenCategoryId <= 0L ||
            record.sourceId == null || record.mangaUrl.isNullOrBlank() ||
            record.originalCategoryIds.any { it <= 0L || it == record.frozenCategoryId }
        ) {
            continue
        }

        val previous = current[id]
        if (previous != null) {
            // The caller verified the unique source/URL and exact current shelf. Legacy category 0
            // means the default shelf, represented by an empty list in the portable format.
            val linked = if (previous.needsIdentityRepair) {
                previous.recoverIdentity(record.sourceId, record.mangaUrl, true, setOf(record.frozenCategoryId)) ?: continue
            } else {
                previous
            }
            if (linked.originalCategoryIds.filterNot { it == 0L }.toSet() != record.originalCategoryIds.toSet() ||
                linked.copy(originalCategoryIds = record.originalCategoryIds) != record
            ) {
                continue
            }
            if (!previous.needsIdentityRepair) {
                unchanged++
                continue
            }
        }
        merged[id] = record
        changed++
    }

    val conflicts = records.size - changed - unchanged
    return if (changed > 0 && !save(merged)) {
        FrozenImportResult(unchanged, conflicts, writeFailed = changed)
    } else {
        FrozenImportResult(changed + unchanged, conflicts)
    }
}
// KMK <--

internal object FrozenIdentityPolicy {
    // KMK -->
    fun matchesKnownFields(recordedSource: Long?, recordedUrl: String?, actualSource: Long, actualUrl: String): Boolean =
        actualUrl.isNotBlank() && (recordedSource == null || recordedSource == actualSource) &&
            (recordedUrl.isNullOrBlank() || recordedUrl == actualUrl)
    // KMK <--

    fun accept(
        recordedSource: Long?,
        recordedUrl: String?,
        actualSource: Long,
        actualUrl: String,
        favorite: Boolean,
        onRecordedShelf: Boolean,
    ): Boolean {
        // KMK -->
        if (!matchesKnownFields(recordedSource, recordedUrl, actualSource, actualUrl)) return false
        // KMK <--
        return (recordedSource != null && !recordedUrl.isNullOrBlank()) || (favorite && onRecordedShelf)
    }
}

@Serializable
private data class LibraryAuditStateFile(
    val frozenRecords: List<FrozenMangaRecord> = emptyList(),
    val manuallyExemptIds: Set<Long> = emptySet(),
    val dismissedDuplicatePairs: Set<String> = emptySet(),
)

data class AuditMangaSnapshot(
    val mangaId: Long,
    val sourceId: Long,
    val title: String,
    val isOngoing: Boolean,
    val isPinned: Boolean,
    val categoryIds: List<Long>,
    val latestChapterNumber: Double,
    val latestChapterTimestamp: Long, // max(dateUpload, dateFetch), 0 если глав нет
    val unreadCount: Int,
    val altTitles: List<String> = emptyList(),
    val coverDHash: Long? = null,
    val author: String? = null,
    val artist: String? = null,
    val catalogIds: Set<TakimiTitleEngine.CatalogId> = emptySet(),
    val mangaUrl: String? = null,
    val sourceTitle: String = title,
)

data class FreezeActionPlan(
    val mangaId: Long,
    val targetCategoryIds: List<Long>,
    val daysSinceUpdate: Long,
)

data class RestoreActionPlan(
    val mangaId: Long,
    val restoreCategoryIds: List<Long>,
    val reason: String,
)

data class DuplicateMangaPair(
    val firstMangaId: Long,
    val firstTitle: String,
    val firstSourceId: Long,
    val secondMangaId: Long,
    val secondTitle: String,
    val secondSourceId: Long,
    val matchReason: String,
    // KMK -->
    val selectedByDefault: Boolean = false,
    // KMK <--
)

object TakimiLibraryAudit {
    const val AUTO_FREEZE_ENABLED_PREF_KEY = "takimisu_audit_auto_freeze_enabled_v1"
    const val STALE_DAYS_PREF_KEY = "takimisu_audit_stale_days_v1"
    const val FROZEN_CATEGORY_ID_PREF_KEY = "takimisu_audit_frozen_category_id_v1"
    const val SKIP_PINNED_PREF_KEY = "takimisu_audit_skip_pinned_v1"
    const val DEFAULT_FROZEN_CATEGORY_NAME = "На паузе (давно без глав)"

    private const val FILE_NAME = "takimisu_library_audit.json"
    private const val EPS = 0.001

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _frozenByMangaId = MutableStateFlow<Map<Long, FrozenMangaRecord>>(emptyMap())
    val frozenByMangaId: StateFlow<Map<Long, FrozenMangaRecord>> = _frozenByMangaId.asStateFlow()

    private val _exemptIds = MutableStateFlow<Set<Long>>(emptySet())
    val exemptIds: StateFlow<Set<Long>> = _exemptIds.asStateFlow()

    private val _dismissedDuplicatePairs = MutableStateFlow<Set<String>>(emptySet())
    val dismissedDuplicatePairs: StateFlow<Set<String>> = _dismissedDuplicatePairs.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (storageFile == null) {
                storageFile = File(context.applicationContext.filesDir, FILE_NAME)
            }
            if (!loaded) {
                loadFromDiskLocked()
            }
        }
    }

    fun isFrozen(mangaId: Long): Boolean = _frozenByMangaId.value.containsKey(mangaId)

    /**
     * Находит онгоинги, у которых давно не выходило глав, и готовит план переноса
     * в полку [frozenCategoryId] (убирая из основных полок).
     */
    fun planAutoFreeze(
        library: List<AuditMangaSnapshot>,
        frozenCategoryId: Long,
        staleDays: Int = 90,
        skipPinned: Boolean = true,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<FreezeActionPlan> {
        if (frozenCategoryId <= 0L) return emptyList()
        val thresholdMs = TimeUnit.DAYS.toMillis(staleDays.coerceIn(14, 730).toLong())
        val alreadyFrozen = _frozenByMangaId.value
        val exempt = _exemptIds.value

        return library.mapNotNull { item ->
            if (item.mangaId <= 0L || !item.isOngoing || !item.latestChapterNumber.isFinite()) return@mapNotNull null
            if (skipPinned && item.isPinned) return@mapNotNull null
            if (item.mangaId in alreadyFrozen || item.mangaId in exempt) return@mapNotNull null
            if (frozenCategoryId in item.categoryIds) return@mapNotNull null
            if (item.mangaUrl.isNullOrBlank() || item.latestChapterTimestamp !in 1L..nowMillis) return@mapNotNull null

            val elapsedMs = nowMillis - item.latestChapterTimestamp
            if (elapsedMs < thresholdMs) return@mapNotNull null

            FreezeActionPlan(
                mangaId = item.mangaId,
                targetCategoryIds = listOf(frozenCategoryId),
                daysSinceUpdate = TimeUnit.MILLISECONDS.toDays(elapsedMs),
            )
        }.sortedByDescending { it.daysSinceUpdate }
    }

    /**
     * Сохраняет исходные категории до изменения категорий в БД.
     */
    // KMK -->
    fun commitFrozen(
        snapshot: AuditMangaSnapshot,
        frozenCategoryId: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): FrozenMangaRecord? {
        synchronized(lock) {
            if (!loaded || snapshot.mangaId <= 0L || frozenCategoryId <= 0L ||
                snapshot.mangaUrl.isNullOrBlank() || snapshot.latestChapterTimestamp !in 1L..nowMillis ||
                snapshot.mangaId in _frozenByMangaId.value || snapshot.mangaId in _exemptIds.value
            ) {
                return null
            }
            if (!snapshot.isOngoing || !snapshot.latestChapterNumber.isFinite() || frozenCategoryId in snapshot.categoryIds) {
                return null
            }
            val cleanOriginal = snapshot.categoryIds.filter { it != frozenCategoryId && it > 0L }.distinct()
            val record = FrozenMangaRecord(
                mangaId = snapshot.mangaId,
                originalCategoryIds = cleanOriginal,
                frozenCategoryId = frozenCategoryId,
                lastKnownChapterNumber = snapshot.latestChapterNumber,
                lastKnownChapterTimestamp = snapshot.latestChapterTimestamp,
                frozenAtMillis = nowMillis,
                sourceId = snapshot.sourceId,
                mangaUrl = snapshot.mangaUrl,
            )
            val saved = updateStateLocked(
                frozen = _frozenByMangaId.value + (snapshot.mangaId to record),
                exempt = _exemptIds.value - snapshot.mangaId,
            )
            return record.takeIf { saved }
        }
    }
    // KMK <--

    /**
     * Вызывается из LibraryUpdateJob после обновления тайтла.
     * Если вышли новые главы — возвращает план автоматического возврата на исходные полки.
     */
    fun evaluateAutoRestoreOnUpdate(
        mangaId: Long,
        addedChaptersCount: Int,
        latestChapterNumber: Double,
        latestChapterTimestamp: Long,
        existingValidCategoryIds: Set<Long>,
    ): RestoreActionPlan? {
        if (!loaded) return null
        val record = _frozenByMangaId.value[mangaId] ?: return null

        val hasNewChapter = addedChaptersCount > 0 ||
            latestChapterNumber > record.lastKnownChapterNumber + EPS ||
            (latestChapterTimestamp > record.lastKnownChapterTimestamp && latestChapterTimestamp > record.frozenAtMillis)

        if (!hasNewChapter) return null

        // Фильтруем удалённые категории; если список пуст — возвращаем в «По умолчанию» (emptyList)
        val restoredCategories = record.originalCategoryIds
            .filter { it in existingValidCategoryIds && it != record.frozenCategoryId }
            .distinct()

        return RestoreActionPlan(
            mangaId = mangaId,
            restoreCategoryIds = restoredCategories,
            reason = if (addedChaptersCount > 0) "Вышло новых глав: $addedChaptersCount" else "Обновилась последняя глава",
        )
    }

    // KMK -->
    /** Complete a thaw or withdraw just the reservation whose shelf move did not happen. */
    internal fun finishFrozenRecord(expected: FrozenMangaRecord): Boolean = synchronized(lock) {
        if (_frozenByMangaId.value[expected.mangaId] !== expected) return@synchronized false
        updateStateLocked(
            frozen = _frozenByMangaId.value - expected.mangaId,
            exempt = _exemptIds.value,
        )
    }
    // KMK <--

    /**
     * Вызывается, если пользователь сам убрал тайтл из полки «На паузе» —
     * ставит защиту, чтобы следующий аудит не перенёс его обратно.
     */
    fun markManuallyUnfrozen(mangaId: Long) {
        synchronized(lock) {
            updateStateLocked(
                frozen = _frozenByMangaId.value - mangaId,
                exempt = _exemptIds.value + mangaId,
            )
        }
    }

    fun clearExemptions() {
        synchronized(lock) {
            if (_exemptIds.value.isEmpty()) return
            updateStateLocked(_frozenByMangaId.value, emptySet())
        }
    }

    /**
     * Поиск скрытых дублей одного тайтла на разных источниках внутри библиотеки.
     */
    private data class IndexedAuditItem(
        val item: AuditMangaSnapshot,
        val mainNorm: String,
        val mainCompact: String,
        val allNorms: Set<String>,
        val allCompacts: Map<String, String>,
        val tokens: Set<String>,
        val editionTags: Set<String>,
    )

    private val duplicateAltStopWords = setOf(
        "описание", "нет описания", "описание отсутствует", "синопсис", "сюжет",
        "манга", "манхва", "маньхуа", "вебтун", "комикс", "ранобэ", "новелла",
        "от переводчика", "примечание", "перевод", "онгоинг", "завершено", "завершен",
        "продолжается", "приостановлено", "заморожено", "неизвестно", "отсутствует",
        "description", "synopsis", "summary", "ongoing", "completed", "hiatus",
        "manhwa", "manhua", "manga", "webtoon", "comic", "novel", "unknown", "none",
    )

    fun makePairKey(id1: Long, id2: Long): String = "${minOf(id1, id2)}_${maxOf(id1, id2)}"

    // KMK -->
    fun extractEditionTags(raw: String): Set<String> = TakimiTitleEngine.editionTags(raw)
    // KMK <--

    fun dismissDuplicatePair(firstMangaId: Long, secondMangaId: Long) {
        if (firstMangaId <= 0L || secondMangaId <= 0L || firstMangaId == secondMangaId) return
        synchronized(lock) {
            val key = makePairKey(firstMangaId, secondMangaId)
            if (key in _dismissedDuplicatePairs.value) return
            updateStateLocked(
                frozen = _frozenByMangaId.value,
                exempt = _exemptIds.value,
                dismissedPairs = _dismissedDuplicatePairs.value + key,
            )
        }
    }

    fun clearDismissedDuplicates() {
        synchronized(lock) {
            if (_dismissedDuplicatePairs.value.isEmpty()) return
            updateStateLocked(
                frozen = _frozenByMangaId.value,
                exempt = _exemptIds.value,
                dismissedPairs = emptySet(),
            )
        }
    }

    fun getDismissedDuplicatesCount(): Int = _dismissedDuplicatePairs.value.size

    fun findPotentialDuplicates(library: List<AuditMangaSnapshot>): List<DuplicateMangaPair> {
        if (library.size < 2) return emptyList()
        val dismissed = _dismissedDuplicatePairs.value
        val indexed = library.map { item ->
            val mainNorm = normalizeTitle(item.title)
            val mainCompact = mainNorm.replace(" ", "")
            val allRaw = buildList {
                add(item.title)
                // KMK -->
                add(item.sourceTitle)
                addAll(TakimiTitleEngine.displayAliases(item.sourceTitle))
                addAll(TakimiTitleEngine.displayAliases(item.title))
                // KMK <--
                addAll(item.altTitles)
            }
            val allNorms = allRaw
                .map { normalizeTitle(it) }
                .filter { it.length >= 4 && it !in duplicateAltStopWords }
                .toSet()
            val allCompacts = LinkedHashMap<String, String>()
            for (n in allNorms) {
                val c = n.replace(" ", "")
                if (c.length >= 8 && c !in allCompacts) {
                    allCompacts[c] = n
                }
            }
            val tokens = mainNorm.split(' ').filter { it.length >= 4 }.toSet()
            val editionTags = extractEditionTags(item.sourceTitle.ifBlank { item.title })
            IndexedAuditItem(
                item = item,
                mainNorm = mainNorm,
                mainCompact = mainCompact,
                allNorms = allNorms,
                allCompacts = allCompacts,
                tokens = tokens,
                editionTags = editionTags,
            )
        }

        val pairs = mutableListOf<DuplicateMangaPair>()
        val seenKeys = HashSet<String>()

        // KMK -->
        // Only intersect real title or catalog keys. A cheap cover comparison still finds
        // pairs with unrelated writing systems that share no text keys.
        val titles = mutableMapOf<String, MutableList<Int>>()
        val catalogs = mutableMapOf<TakimiTitleEngine.CatalogId, MutableList<Int>>()
        val covers = mutableListOf<Int>()
        indexed.forEachIndexed { index, entry ->
            entry.allNorms.forEach { titles.getOrPut(it.replace(" ", "")) { mutableListOf() }.add(index) }
            entry.item.catalogIds.forEach { catalogs.getOrPut(it) { mutableListOf() }.add(index) }
            if (entry.item.coverDHash != null) covers.add(index)
        }
        val candidates = java.util.BitSet(indexed.size)
        for (i in indexed.indices) {
            val a = indexed[i]
            candidates.clear()
            a.allNorms.forEach { name -> titles[name.replace(" ", "")]?.forEach { candidates.set(it) } }
            a.item.catalogIds.forEach { id -> catalogs[id]?.forEach { candidates.set(it) } }
            a.item.coverDHash?.let { hash ->
                for (index in covers) {
                    if (index <= i) continue
                    val other = indexed[index].item.coverDHash ?: continue
                    if (java.lang.Long.bitCount(hash xor other) <= 12) candidates.set(index)
                }
            }
            var next = candidates.nextSetBit(i + 1)
            while (next >= 0) {
                val j = next
                next = candidates.nextSetBit(j + 1)
                // KMK <--
                val b = indexed[j]
                if (a.item.mangaId == b.item.mangaId) continue
                if (a.editionTags != b.editionTags) continue

                val coverDist = if (a.item.coverDHash != null && b.item.coverDHash != null) {
                    java.lang.Long.bitCount(a.item.coverDHash xor b.item.coverDHash)
                } else {
                    Int.MAX_VALUE
                }

                // KMK -->
                // With neither a cover nor a possible title/ID match, skip the expensive creator comparison.
                if (coverDist > 12 && a.mainCompact != b.mainCompact &&
                    a.allNorms.none { it in b.allNorms } && a.allCompacts.keys.none { it in b.allCompacts } &&
                    a.item.catalogIds.none { it in b.item.catalogIds }
                ) {
                    continue
                }
                val pairKey = makePairKey(a.item.mangaId, b.item.mangaId)
                if (pairKey in dismissed) continue
                // KMK <--

                val catalogEvidence = TakimiTitleEngine.compareCatalogIds(a.item.catalogIds, b.item.catalogIds)

                val authorMatch = TakimiTitleEngine.compareCreators(a.item.author, b.item.author)
                val artistMatch = TakimiTitleEngine.compareCreators(a.item.artist, b.item.artist)
                val authorsOverlap = authorMatch == TakimiTitleEngine.CreatorMatch.MATCH ||
                    artistMatch == TakimiTitleEngine.CreatorMatch.MATCH
                val creatorConflict = authorMatch == TakimiTitleEngine.CreatorMatch.CONFLICT ||
                    artistMatch == TakimiTitleEngine.CreatorMatch.CONFLICT
                val exactMainMatch = a.mainNorm.length >= 4 && a.mainNorm == b.mainNorm
                val compactMainMatch = a.mainCompact.length >= 6 && a.mainCompact == b.mainCompact
                if (creatorConflict && !exactMainMatch && !compactMainMatch && !catalogEvidence.agreement) continue

                // KMK --> A shared series alias must not merge different numbered installments.
                if (!catalogEvidence.agreement && !exactMainMatch &&
                    TakimiTitleEngine.differentInstallments(a.item.sourceTitle, b.item.sourceTitle)
                ) {
                    continue
                }
                // KMK <--
                val matchedNormAlts = a.allNorms.intersect(b.allNorms)
                val matchedCompactAlts = a.allCompacts.keys.intersect(b.allCompacts.keys)
                    .mapNotNull { a.allCompacts[it] }
                val allMatchedAlts = (matchedNormAlts + matchedCompactAlts)
                    .distinct()
                    .sortedByDescending { it.length }

                val strongAltMatch = allMatchedAlts.firstOrNull { alt ->
                    val isMultiWord = ' ' in alt && alt.length >= 7
                    val isEastAsianTitle = alt.length >= 4 && alt.all { ch ->
                        ch == ' ' || Character.UnicodeScript.of(ch.code) in setOf(
                            Character.UnicodeScript.HAN,
                            Character.UnicodeScript.HANGUL,
                            Character.UnicodeScript.HIRAGANA,
                            Character.UnicodeScript.KATAKANA,
                        )
                    }
                    // KMK --> One common alias from two descriptions may just be boilerplate.
                    val matchesHeading = alt == a.mainNorm || alt == b.mainNorm ||
                        alt.replace(" ", "") == a.mainCompact || alt.replace(" ", "") == b.mainCompact
                    (matchesHeading && (isMultiWord || isEastAsianTitle || alt.length >= 6)) ||
                        allMatchedAlts.size >= 2 || coverDist <= 12 || authorsOverlap
                    // KMK <--
                }

                val reason = when {
                    catalogEvidence.agreement && catalogEvidence.conflict -> "Конфликт идентификаторов каталогов (проверить вручную)"
                    catalogEvidence.agreement && creatorConflict -> "Совпадение ID каталога, разные авторы (проверить вручную)"
                    catalogEvidence.agreement -> "Общий ID произведения в каталоге (проверить вручную)"
                    catalogEvidence.conflict && (exactMainMatch || compactMainMatch || strongAltMatch != null) -> "Похожие названия, разные ID каталога (проверить вручную)"
                    catalogEvidence.conflict -> null
                    (exactMainMatch || compactMainMatch) && creatorConflict -> "Похожее название, разные авторы (проверить вручную)"
                    exactMainMatch -> "Точное совпадение названия"
                    compactMainMatch -> "Совпадение без дефисов/пробелов"
                    strongAltMatch != null -> "Альт. название: «${strongAltMatch.take(40)}»"
                    coverDist <= 5 && authorsOverlap && !creatorConflict -> "Похожие обложки и авторы (проверить вручную)"
                    coverDist <= 12 && !creatorConflict && (
                        a.tokens.intersect(b.tokens).size >= 2 ||
                            (
                                a.mainCompact.length >= 8 && b.mainCompact.length >= 8 &&
                                    (a.mainCompact.contains(b.mainCompact.take(8)) || b.mainCompact.contains(a.mainCompact.take(8)))
                                )
                        ) -> "Похожее название и обложка"
                    else -> null
                } ?: continue

                if (seenKeys.add(pairKey)) {
                    pairs += DuplicateMangaPair(
                        firstMangaId = a.item.mangaId,
                        firstTitle = a.item.title,
                        firstSourceId = a.item.sourceId,
                        secondMangaId = b.item.mangaId,
                        secondTitle = b.item.title,
                        secondSourceId = b.item.sourceId,
                        matchReason = reason,
                        // KMK -->
                        selectedByDefault = !creatorConflict && !catalogEvidence.conflict &&
                            (catalogEvidence.agreement || (exactMainMatch && authorsOverlap)),
                        // KMK <--
                    )
                }
            }
        }
        return pairs
    }

    fun migrateMangaId(
        fromId: Long,
        toId: Long,
        replace: Boolean,
        from: tachiyomi.domain.manga.model.Manga? = null,
        to: tachiyomi.domain.manga.model.Manga? = null,
        targetCategories: Set<Long> = emptySet(),
    ): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        synchronized(lock) {
            if (!loaded) return false
            var nextFrozen = _frozenByMangaId.value
            var nextExempt = _exemptIds.value
            var nextDismissed = _dismissedDuplicatePairs.value
            var changed = false

            val rec = nextFrozen[fromId]
            if (rec != null) {
                if (from == null || to == null || from.id != fromId || to.id != toId ||
                    rec.sourceId != from.source || rec.mangaUrl != from.url ||
                    targetCategories.filter { it > 0L }.toSet() != setOf(rec.frozenCategoryId) ||
                    toId in nextExempt
                ) {
                    return false
                }
                val transferred = rec.copy(mangaId = toId, sourceId = to.source, mangaUrl = to.url)
                val previous = nextFrozen[toId]
                if (previous != null && previous != transferred) return false
                val m = nextFrozen.toMutableMap()
                if (replace) m.remove(fromId)
                m[toId] = transferred
                nextFrozen = m
                changed = true
            }
            if (fromId in nextExempt) {
                val s = nextExempt.toMutableSet()
                if (replace) s.remove(fromId)
                s.add(toId)
                nextExempt = s
                changed = true
            }
            val affectedPairs = nextDismissed.filter { key ->
                val parts = key.split('_')
                parts.size == 2 && (parts[0].toLongOrNull() == fromId || parts[1].toLongOrNull() == fromId)
            }
            if (affectedPairs.isNotEmpty()) {
                val d = nextDismissed.toMutableSet()
                for (key in affectedPairs) {
                    val parts = key.split('_')
                    val a = parts[0].toLongOrNull() ?: continue
                    val b = parts[1].toLongOrNull() ?: continue
                    if (replace) d.remove(key)
                    val other = if (a == fromId) b else a
                    if (other != toId && other > 0L) {
                        d.add(makePairKey(toId, other))
                    }
                }
                nextDismissed = d
                changed = true
            }
            return !changed || updateStateLocked(nextFrozen, nextExempt, nextDismissed)
        }
    }

    /** Compare-and-set, one atomic write for a batch; never alter original categories or chapter history. */
    internal fun repairFrozenIdentities(repairs: List<Pair<FrozenMangaRecord, FrozenMangaRecord>>): Boolean = synchronized(lock) {
        if (!loaded) return@synchronized false
        val next = _frozenByMangaId.value.toMutableMap()
        for ((expected, replacement) in repairs) {
            if (next[expected.mangaId] != expected || !expected.needsIdentityRepair) continue
            if (replacement.sourceId == null || replacement.mangaUrl.isNullOrBlank() ||
                (expected.sourceId != null && expected.sourceId != replacement.sourceId) ||
                (!expected.mangaUrl.isNullOrBlank() && expected.mangaUrl != replacement.mangaUrl) ||
                expected.copy(sourceId = replacement.sourceId, mangaUrl = replacement.mangaUrl) != replacement
            ) {
                continue
            }
            next[expected.mangaId] = replacement
        }
        next == _frozenByMangaId.value || updateStateLocked(next, _exemptIds.value)
    }

    // KMK -->
    internal fun applyFrozenReview(entries: List<FrozenReviewEntry>): Boolean = synchronized(lock) {
        if (!loaded) return@synchronized false
        val next = reviewedFrozenState(_frozenByMangaId.value, entries) ?: return@synchronized false
        updateStateLocked(next, _exemptIds.value)
    }
    // KMK <--

    fun exportFrozenRecords(): List<FrozenMangaRecord> = _frozenByMangaId.value.values.toList()

    fun exportFrozenRecordsStrict(): List<FrozenMangaRecord> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _frozenByMangaId.value.values.toList()
    }

    // KMK -->
    internal fun importFrozenRecords(records: List<FrozenMangaRecord>): FrozenImportResult = synchronized(lock) {
        if (!loaded) return@synchronized FrozenImportResult(writeFailed = records.size)
        mergeFrozenRecords(_frozenByMangaId.value, _exemptIds.value, records) { merged ->
            updateStateLocked(merged, _exemptIds.value)
        }
    }
    // KMK <--

    fun exportExemptIds(): Set<Long> = _exemptIds.value

    fun exportExemptIdsStrict(): Set<Long> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _exemptIds.value.toSet()
    }

    fun importExemptIds(ids: Collection<Long>) {
        importExemptIdsChecked(ids)
    }

    fun importExemptIdsChecked(ids: Collection<Long>): Boolean = synchronized(lock) {
        if (!loaded || ids.any { it <= 0L }) return@synchronized false
        val merged = _exemptIds.value + ids
        if (merged == _exemptIds.value) return@synchronized true
        updateStateLocked(_frozenByMangaId.value, merged, _dismissedDuplicatePairs.value)
    }

    fun exportDismissedDuplicatePairs(): Set<String> = _dismissedDuplicatePairs.value

    fun exportDismissedDuplicatePairsStrict(): Set<String> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _dismissedDuplicatePairs.value.toSet()
    }

    fun importDismissedDuplicatePairs(pairs: Collection<Pair<Long, Long>>) {
        importDismissedDuplicatePairsChecked(pairs)
    }

    fun importDismissedDuplicatePairsChecked(pairs: Collection<Pair<Long, Long>>): Boolean = synchronized(lock) {
        if (!loaded || pairs.any { (a, b) -> a <= 0L || b <= 0L || a == b }) return@synchronized false
        val keys = pairs.map { (a, b) -> makePairKey(a, b) }
        val merged = _dismissedDuplicatePairs.value + keys
        if (merged == _dismissedDuplicatePairs.value) return@synchronized true
        updateStateLocked(_frozenByMangaId.value, _exemptIds.value, merged)
    }

    private fun normalizeTitle(raw: String): String = TakimiTitleEngine.normalize(raw)

    // KMK -->
    internal fun <T> restoreWith(batch: PortableRestoreBatch, write: () -> T): T =
        batch.change(
            lock,
            { Triple(_frozenByMangaId.value, _exemptIds.value, _dismissedDuplicatePairs.value) },
            { updateStateLocked(it.first, it.second, it.third) },
            write,
        )
    // KMK <--

    private fun updateStateLocked(
        frozen: Map<Long, FrozenMangaRecord>,
        exempt: Set<Long>,
        dismissedPairs: Set<String> = _dismissedDuplicatePairs.value,
    ): Boolean {
        if (!saveToDiskLocked(frozen, exempt, dismissedPairs)) return false
        _frozenByMangaId.value = frozen.toMap()
        _exemptIds.value = exempt.toSet()
        _dismissedDuplicatePairs.value = dismissedPairs.toSet()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        try {
            val parsed = json.decodeFromString<LibraryAuditStateFile>(
                AtomicFile(file).readFully().toString(Charsets.UTF_8),
            )
            require(parsed.frozenRecords.distinctBy { it.mangaId }.size == parsed.frozenRecords.size)
            _frozenByMangaId.value = parsed.frozenRecords
                .filter { it.mangaId > 0L && it.frozenCategoryId > 0L }
                .associateBy { it.mangaId }
            _exemptIds.value = parsed.manuallyExemptIds
            _dismissedDuplicatePairs.value = parsed.dismissedDuplicatePairs
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                loaded = true
            } else {
                // KMK -->
                Log.e("TakimiLibraryAudit", "Cannot read audit state [${LogPrivacy.failure(e)}]")
                // KMK <--
            }
        } catch (e: Exception) {
            Log.e("TakimiLibraryAudit", "Cannot read audit state")
        }
    }

    private fun saveToDiskLocked(
        frozen: Map<Long, FrozenMangaRecord>,
        exempt: Set<Long>,
        dismissedPairs: Set<String>,
    ): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        val atomic = AtomicFile(file)
        return try {
            val payload = json.encodeToString(
                LibraryAuditStateFile(
                    frozenRecords = frozen.values.toList(),
                    manuallyExemptIds = exempt,
                    dismissedDuplicatePairs = dismissedPairs,
                ),
            ).toByteArray(Charsets.UTF_8)
            // KMK -->
            atomic.writeVerified(payload) { loaded = false }
            // KMK <--
            true
        } catch (e: Exception) {
            Log.e("TakimiLibraryAudit", "Cannot save audit state")
            false
        }
    }
}
