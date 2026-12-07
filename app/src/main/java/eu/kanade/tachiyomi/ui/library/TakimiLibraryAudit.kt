package eu.kanade.tachiyomi.ui.library

import tachiyomi.core.common.util.TakimiTitleEngine

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
)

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
            if (!item.isOngoing) return@mapNotNull null
            if (skipPinned && item.isPinned) return@mapNotNull null
            if (item.mangaId in alreadyFrozen || item.mangaId in exempt) return@mapNotNull null
            if (frozenCategoryId in item.categoryIds) return@mapNotNull null
            if (item.latestChapterTimestamp <= 0L) return@mapNotNull null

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
     * Фиксирует перенос тайтла в замороженную полку (вызывается после успешного обновления категорий в БД).
     */
    fun commitFrozen(
        snapshot: AuditMangaSnapshot,
        frozenCategoryId: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val cleanOriginal = snapshot.categoryIds.filter { it != frozenCategoryId && it > 0L }.distinct()
            val record = FrozenMangaRecord(
                mangaId = snapshot.mangaId,
                originalCategoryIds = cleanOriginal,
                frozenCategoryId = frozenCategoryId,
                lastKnownChapterNumber = snapshot.latestChapterNumber,
                lastKnownChapterTimestamp = snapshot.latestChapterTimestamp,
                frozenAtMillis = nowMillis,
            )
            updateStateLocked(
                frozen = _frozenByMangaId.value + (snapshot.mangaId to record),
                exempt = _exemptIds.value - snapshot.mangaId,
            )
        }
    }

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

    /**
     * Удаляет запись заморозки после того, как БД вернула тайтл на прежние полки.
     */
    fun commitRestored(mangaId: Long) {
        synchronized(lock) {
            if (!_frozenByMangaId.value.containsKey(mangaId)) return
            updateStateLocked(
                frozen = _frozenByMangaId.value - mangaId,
                exempt = _exemptIds.value - mangaId,
            )
        }
    }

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
        val authorTokens: Set<String>,
        val authorScript: Int, // 0 = unknown, 1 = latin, 2 = cyrillic, 3 = other/mixed
    )

    private val duplicateAltStopWords = setOf(
        "описание", "нет описания", "описание отсутствует", "синопсис", "сюжет",
        "манга", "манхва", "маньхуа", "вебтун", "комикс", "ранобэ", "новелла",
        "от переводчика", "примечание", "перевод", "онгоинг", "завершено", "завершен",
        "продолжается", "приостановлено", "заморожено", "неизвестно", "отсутствует",
        "description", "synopsis", "summary", "ongoing", "completed", "hiatus",
        "manhwa", "manhua", "manga", "webtoon", "comic", "novel", "unknown", "none",
    )

    private val unknownAuthorTokens = setOf(
        "неизвестный", "неизвестно", "автор", "unknown", "author", "artist", "none", "null", "studio",
    )

    private fun parseAuthorInfo(raw: String?): Pair<Set<String>, Int> {
        if (raw.isNullOrBlank()) return emptySet<String>() to 0
        val norm = normalizeTitle(raw)
        if (norm.isBlank()) return emptySet<String>() to 0
        val tokens = norm.split(' ')
            .filter { it.length >= 3 && it !in unknownAuthorTokens }
            .toSet()
        if (tokens.isEmpty()) return emptySet<String>() to 0
        val joined = tokens.joinToString("")
        val hasLat = joined.any { it in 'a'..'z' }
        val hasCyr = joined.any { it in '\u0430'..'\u044f' || it == 'ё' }
        val script = when {
            hasLat && !hasCyr -> 1
            hasCyr && !hasLat -> 2
            else -> 3
        }
        return tokens to script
    }

    fun makePairKey(id1: Long, id2: Long): String = "${minOf(id1, id2)}_${maxOf(id1, id2)}"

    fun extractEditionTags(raw: String): Set<String> {
        val low = raw.lowercase()
        val tags = mutableSetOf<String>()
        if (Regex("""(?:\bremake\b|ремейк|римейк)""").containsMatchIn(low)) tags += "remake"
        if (Regex("""(?:\breboot\b|ребут|перезапуск)""").containsMatchIn(low)) tags += "reboot"
        if (Regex("""(?:\bnovel\b|\bln\b|новелл|ранобэ)""").containsMatchIn(low)) tags += "novel"
        if (Regex("""(?:spin[\s-]?off|спин[\s-]?офф|ответвлен)""").containsMatchIn(low)) tags += "spinoff"
        if (Regex("""(?:one[\s-]?shot|ваншот|сингл)""").containsMatchIn(low)) tags += "oneshot"
        if (Regex("""(?:\banthology\b|антологи)""").containsMatchIn(low)) tags += "anthology"
        if (Regex("""(?:\bdoujinshi\b|додзинси|fan[\s-]?comic|фан[\s-]?комикс)""").containsMatchIn(low)) tags += "doujin"
        if (Regex("""(?:\bcolored\b|\bfull\s*color\b|цветн\p{L}*|в\s+цвете)""").containsMatchIn(low)) tags += "colored"
        if (Regex("""(?:\bsequel\b|сиквел|\bprequel\b|приквел)""").containsMatchIn(low)) tags += "sequel"
        return tags
    }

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
            val editionTags = extractEditionTags(item.title)
            val (authorTokens, authorScript) = parseAuthorInfo(item.author)
            IndexedAuditItem(
                item = item,
                mainNorm = mainNorm,
                mainCompact = mainCompact,
                allNorms = allNorms,
                allCompacts = allCompacts,
                tokens = tokens,
                editionTags = editionTags,
                authorTokens = authorTokens,
                authorScript = authorScript,
            )
        }

        val pairs = mutableListOf<DuplicateMangaPair>()
        val seenKeys = HashSet<String>()

        for (i in indexed.indices) {
            val a = indexed[i]
            for (j in (i + 1) until indexed.size) {
                val b = indexed[j]
                if (a.item.mangaId == b.item.mangaId) continue
                if (a.editionTags != b.editionTags) continue
                val pairKey = makePairKey(a.item.mangaId, b.item.mangaId)
                if (pairKey in dismissed) continue

                val coverDist = if (a.item.coverDHash != null && b.item.coverDHash != null) {
                    java.lang.Long.bitCount(a.item.coverDHash xor b.item.coverDHash)
                } else {
                    Int.MAX_VALUE
                }

                val sameScriptKnownAuthors = a.authorScript in 1..2 && a.authorScript == b.authorScript &&
                    a.authorTokens.isNotEmpty() && b.authorTokens.isNotEmpty()
                val authorsOverlap = a.authorTokens.isNotEmpty() && b.authorTokens.isNotEmpty() &&
                    a.authorTokens.any { it in b.authorTokens }

                val exactMainMatch = a.mainNorm.length >= 4 && a.mainNorm == b.mainNorm
                val compactMainMatch = a.mainCompact.length >= 6 && a.mainCompact == b.mainCompact
                val strongMultiWordExact = (exactMainMatch || compactMainMatch) &&
                    a.mainNorm.contains(' ') &&
                    a.mainNorm.length >= 10

                // Разные авторы + разные обложки отсекают пару (однословные омонимы "Кости"/"Контроль" остаются защищены)
                if (!strongMultiWordExact && sameScriptKnownAuthors && !authorsOverlap && coverDist > 12) continue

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
                            Character.UnicodeScript.HAN, Character.UnicodeScript.HANGUL,
                            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                        )
                    }
                    isMultiWord || isEastAsianTitle || allMatchedAlts.size >= 2 || coverDist <= 12 || authorsOverlap
                }

                val reason = when {
                    exactMainMatch -> "Точное совпадение названия"
                    compactMainMatch -> "Совпадение без дефисов/пробелов"
                    strongAltMatch != null -> "Альт. название: «${strongAltMatch.take(40)}»"
                    coverDist <= 5 -> "Совпадение обложки (dHash)"
                    coverDist <= 12 && (
                        a.tokens.intersect(b.tokens).size >= 2 ||
                            (a.mainCompact.length >= 8 && b.mainCompact.length >= 8 &&
                                (a.mainCompact.contains(b.mainCompact.take(8)) || b.mainCompact.contains(a.mainCompact.take(8))))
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
                    )
                }
            }
        }
        return pairs
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean) {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return
        synchronized(lock) {
            var nextFrozen = _frozenByMangaId.value
            var nextExempt = _exemptIds.value
            var nextDismissed = _dismissedDuplicatePairs.value
            var changed = false

            val rec = nextFrozen[fromId]
            if (rec != null) {
                val m = nextFrozen.toMutableMap()
                if (replace) m.remove(fromId)
                if (!m.containsKey(toId)) m[toId] = rec.copy(mangaId = toId)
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
            if (changed) {
                updateStateLocked(nextFrozen, nextExempt, nextDismissed)
            }
        }
    }

    fun exportFrozenRecords(): List<FrozenMangaRecord> = _frozenByMangaId.value.values.toList()

    fun importFrozenRecords(records: List<FrozenMangaRecord>) {
        if (records.isEmpty()) return
        synchronized(lock) {
            val merged = _frozenByMangaId.value.toMutableMap()
            records.forEach { rec ->
                if (rec.mangaId > 0L && rec.frozenCategoryId > 0L) {
                    val prev = merged[rec.mangaId]
                    if (prev == null || rec.frozenAtMillis >= prev.frozenAtMillis) {
                        merged[rec.mangaId] = rec
                    }
                }
            }
            updateStateLocked(merged, _exemptIds.value)
        }
    }

    fun exportExemptIds(): Set<Long> = _exemptIds.value

    fun importExemptIds(ids: Collection<Long>) {
        val clean = ids.filter { it > 0L }.toSet()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val merged = _exemptIds.value + clean
            if (merged.size != _exemptIds.value.size) {
                updateStateLocked(_frozenByMangaId.value, merged, _dismissedDuplicatePairs.value)
            }
        }
    }

    fun exportDismissedDuplicatePairs(): Set<String> = _dismissedDuplicatePairs.value

    fun importDismissedDuplicatePairs(pairs: Collection<Pair<Long, Long>>) {
        val keys = pairs.mapNotNull { (a, b) ->
            if (a > 0L && b > 0L && a != b) makePairKey(a, b) else null
        }.toSet()
        if (keys.isEmpty()) return
        synchronized(lock) {
            val merged = _dismissedDuplicatePairs.value + keys
            if (merged.size != _dismissedDuplicatePairs.value.size) {
                updateStateLocked(_frozenByMangaId.value, _exemptIds.value, merged)
            }
        }
    }

    private fun normalizeTitle(raw: String): String = TakimiTitleEngine.normalize(raw)

    private fun updateStateLocked(
        frozen: Map<Long, FrozenMangaRecord>,
        exempt: Set<Long>,
        dismissedPairs: Set<String> = _dismissedDuplicatePairs.value,
    ) {
        _frozenByMangaId.value = frozen
        _exemptIds.value = exempt
        _dismissedDuplicatePairs.value = dismissedPairs
        saveToDiskLocked(frozen, exempt, dismissedPairs)
    }

    private fun loadFromDiskLocked() {
        loaded = true
        val file = storageFile ?: return
        if (!file.exists()) return
        val parsed = runCatching {
            json.decodeFromString<LibraryAuditStateFile>(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        _frozenByMangaId.value = parsed.frozenRecords
            .filter { it.mangaId > 0L && it.frozenCategoryId > 0L }
            .associateBy { it.mangaId }
        _exemptIds.value = parsed.manuallyExemptIds
        _dismissedDuplicatePairs.value = parsed.dismissedDuplicatePairs
    }

    private fun saveToDiskLocked(
        frozen: Map<Long, FrozenMangaRecord>,
        exempt: Set<Long>,
        dismissedPairs: Set<String>,
    ) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(
                LibraryAuditStateFile(
                    frozenRecords = frozen.values.toList(),
                    manuallyExemptIds = exempt,
                    dismissedDuplicatePairs = dismissedPairs,
                ),
            )
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}