package eu.kanade.tachiyomi.ui.library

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
    private val bracketNoiseRegex = Regex("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}""")
    private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
    private val multiSpaceRegex = Regex("""\s+""")

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _frozenByMangaId = MutableStateFlow<Map<Long, FrozenMangaRecord>>(emptyMap())
    val frozenByMangaId: StateFlow<Map<Long, FrozenMangaRecord>> = _frozenByMangaId.asStateFlow()

    private val _exemptIds = MutableStateFlow<Set<Long>>(emptySet())
    val exemptIds: StateFlow<Set<Long>> = _exemptIds.asStateFlow()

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
    fun findPotentialDuplicates(library: List<AuditMangaSnapshot>): List<DuplicateMangaPair> {
        if (library.size < 2) return emptyList()
        val normalized = library.map { item ->
            val norm = normalizeTitle(item.title)
            val compact = norm.replace(" ", "")
            Triple(item, norm, compact)
        }.filter { it.second.length >= 4 }

        val pairs = mutableListOf<DuplicateMangaPair>()
        val seenKeys = HashSet<String>()

        for (i in normalized.indices) {
            val (a, normA, compactA) = normalized[i]
            for (j in (i + 1) until normalized.size) {
                val (b, normB, compactB) = normalized[j]
                if (a.mangaId == b.mangaId || a.sourceId == b.sourceId) continue

                val reason = when {
                    normA == normB -> "Точное совпадение названия"
                    compactA.length >= 6 && compactA == compactB -> "Совпадение без дефисов/пробелов"
                    else -> null
                } ?: continue

                val pairKey = "${minOf(a.mangaId, b.mangaId)}_${maxOf(a.mangaId, b.mangaId)}"
                if (seenKeys.add(pairKey)) {
                    pairs += DuplicateMangaPair(
                        firstMangaId = a.mangaId,
                        firstTitle = a.title,
                        firstSourceId = a.sourceId,
                        secondMangaId = b.mangaId,
                        secondTitle = b.title,
                        secondSourceId = b.sourceId,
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
            if (changed) {
                updateStateLocked(nextFrozen, nextExempt)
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

    private fun normalizeTitle(raw: String): String {
        val cleaned = raw.lowercase()
            .replace(bracketNoiseRegex, " ")
            .replace('ё', 'е')
            .replace(nonWordRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
        return cleaned
    }

    private fun updateStateLocked(frozen: Map<Long, FrozenMangaRecord>, exempt: Set<Long>) {
        _frozenByMangaId.value = frozen
        _exemptIds.value = exempt
        saveToDiskLocked(frozen, exempt)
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
    }

    private fun saveToDiskLocked(frozen: Map<Long, FrozenMangaRecord>, exempt: Set<Long>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(
                LibraryAuditStateFile(
                    frozenRecords = frozen.values.toList(),
                    manuallyExemptIds = exempt,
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