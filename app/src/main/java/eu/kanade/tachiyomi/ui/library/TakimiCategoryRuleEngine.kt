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
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.LogPrivacy
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

@Serializable
enum class CategoryRuleStatusFilter {
    ANY,
    ONGOING,
    COMPLETED,
    HIATUS,
}

@Serializable
data class CategoryAutoRule(
    val categoryId: Long,
    val enabled: Boolean = true,
    val includeTags: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val includeSourceKeywords: List<String> = emptyList(),
    val statusFilter: CategoryRuleStatusFilter = CategoryRuleStatusFilter.ANY,
    val minRating: Int = 0,
    val removeFromDefault: Boolean = true,
    val exclusive: Boolean = false,
    val applyOnAdd: Boolean = true,
    val applyOnBulkSort: Boolean = true,
    val useSynonyms: Boolean = true,
)

@Serializable
private data class CategoryRuleStateFile(
    val rules: List<CategoryAutoRule> = emptyList(),
    val manualLockedMangaIds: Set<Long> = emptySet(),
)

data class CategoryMangaCandidate(
    val mangaId: Long,
    val sourceId: Long,
    val sourceName: String,
    val title: String,
    val genres: List<String>,
    val status: CategoryRuleStatusFilter,
    val rating: Int = 0,
    val isPinned: Boolean = false,
    val currentCategoryIds: List<Long> = emptyList(),
)

data class CategoryRouteDecision(
    val mangaId: Long,
    val targetCategoryIds: List<Long>,
    val matchedCategoryIds: List<Long>,
    val changed: Boolean,
)

data class CategoryRuleTemplate(
    val id: String,
    val displayName: String,
    val defaultTags: List<String>,
    val defaultSources: List<String> = emptyList(),
    val statusFilter: CategoryRuleStatusFilter = CategoryRuleStatusFilter.ANY,
    val exclusive: Boolean = false,
)

object TakimiCategoryRuleEngine {
    const val SILENT_ADD_ENABLED_PREF_KEY = "takimisu_category_silent_add_v1"
    private const val FILE_NAME = "takimisu_category_rules.json"

    val BUILTIN_TEMPLATES: List<CategoryRuleTemplate> = listOf(
        CategoryRuleTemplate(
            id = "nsfw",
            displayName = "Хентай / Додзинси",
            defaultTags = listOf(
                "хентай",
                "hentai",
                "додзинси",
                "doujinshi",
            ),
            defaultSources = listOf("nhentai", "pururin", "8muses", "hitomi", "e-hentai"),
            exclusive = true,
        ),
        CategoryRuleTemplate(
            id = "webtoon",
            displayName = "Вебтуны / Манхва / Маньхуа",
            defaultTags = listOf("вебтун", "webtoon", "манхва", "manhwa", "маньхуа", "manhua", "long strip", "веб"),
        ),
        CategoryRuleTemplate(
            id = "murim",
            displayName = "Мурим / Культивация / Боевые искусства",
            defaultTags = listOf("мурим", "murim", "культивация", "cultivation", "сянься", "уся", "wuxia", "xianxia", "боевые искусства", "martial arts"),
        ),
        CategoryRuleTemplate(
            id = "completed",
            displayName = "Завершённые тайтлы",
            defaultTags = emptyList(),
            statusFilter = CategoryRuleStatusFilter.COMPLETED,
        ),
    )

    // Строгие 1-к-1 переводы RU<->EN (без скрытой склейки 18+ с «взрослое»/adult и «хентай» с nsfw/порно)
    private val BILINGUAL_SYNONYMS: List<Set<String>> = listOf(
        setOf("хентай", "hentai"),
        setOf("adult", "взрослое"),
        setOf("эротика", "erotica"),
        setOf("этти", "ecchi"),
        setOf("додзинси", "doujinshi"),
        setOf("вебтун", "webtoon", "long strip"),
        setOf("манхва", "manhwa"),
        setOf("маньхуа", "manhua"),
        setOf("манга", "manga"),
        setOf("мурим", "murim", "уся", "wuxia"),
        setOf("культивация", "cultivation", "сянься", "xianxia"),
        setOf("боевые искусства", "martial arts"),
        setOf("система", "system", "игровые элементы", "video games"),
        setOf("реинкарнация", "reincarnation", "перерождение"),
        setOf("исекай", "isekai"),
        setOf("фэнтези", "fantasy"),
        setOf("экшен", "action", "боевик"),
        setOf("приключения", "adventure"),
        setOf("романтика", "romance"),
        setOf("комедия", "comedy"),
        setOf("драма", "drama"),
        setOf("сенен", "shounen", "shonen"),
        setOf("сэйнэн", "сейнен", "seinen"),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val multiSpaceRegex = Regex("""\s+""")
    private val tagPartSplitRegex = Regex("""[/,:|]+""")

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _rulesByCategoryId = MutableStateFlow<Map<Long, CategoryAutoRule>>(emptyMap())
    val rulesByCategoryId: StateFlow<Map<Long, CategoryAutoRule>> = _rulesByCategoryId.asStateFlow()

    private val _manualLockedIds = MutableStateFlow<Set<Long>>(emptySet())
    val manualLockedIds: StateFlow<Set<Long>> = _manualLockedIds.asStateFlow()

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

    private fun reservedCategoryId(): Long = Injekt.get<PreferenceStore>()
        .getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).get()

    fun getRule(categoryId: Long): CategoryAutoRule? = _rulesByCategoryId.value[categoryId]

    fun saveRule(rule: CategoryAutoRule) {
        if (rule.categoryId <= 0L) return
        val cleanExclude = rule.excludeTags
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .distinctBy { normalize(it) }
        val excludeNorms = cleanExclude.map { normalize(it) }.toSet()
        val cleanInclude = rule.includeTags
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .distinctBy { normalize(it) }
            .filterNot { normalize(it) in excludeNorms }
        val cleaned = rule.copy(
            includeTags = cleanInclude,
            excludeTags = cleanExclude,
            includeSourceKeywords = rule.includeSourceKeywords
                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                .distinctBy { normalize(it) },
            minRating = rule.minRating.coerceIn(0, 10),
        )
        synchronized(lock) {
            updateStateLocked(
                rules = _rulesByCategoryId.value + (cleaned.categoryId to cleaned),
                locked = _manualLockedIds.value,
            )
        }
    }

    fun applyTemplate(categoryId: Long, templateId: String) {
        val tpl = BUILTIN_TEMPLATES.firstOrNull { it.id == templateId } ?: return
        saveRule(
            CategoryAutoRule(
                categoryId = categoryId,
                enabled = true,
                includeTags = tpl.defaultTags,
                includeSourceKeywords = tpl.defaultSources,
                statusFilter = tpl.statusFilter,
                removeFromDefault = true,
                exclusive = tpl.exclusive,
                applyOnAdd = true,
                applyOnBulkSort = true,
            ),
        )
    }

    fun removeRule(categoryId: Long) {
        synchronized(lock) {
            if (!_rulesByCategoryId.value.containsKey(categoryId)) return
            updateStateLocked(
                rules = _rulesByCategoryId.value - categoryId,
                locked = _manualLockedIds.value,
            )
        }
    }

    fun evaluateOnAdd(
        candidate: CategoryMangaCandidate,
        validCategoryIds: Set<Long>,
    ): CategoryRouteDecision {
        if (!loaded || candidate.mangaId in _manualLockedIds.value || TakimiLibraryAudit.isFrozen(candidate.mangaId)) {
            return CategoryRouteDecision(candidate.mangaId, candidate.currentCategoryIds, emptyList(), false)
        }
        val reserved = reservedCategoryId()
        val activeRules = _rulesByCategoryId.value.values.filter {
            it.enabled && it.applyOnAdd && it.categoryId in validCategoryIds && it.categoryId != reserved
        }
        return evaluateCandidate(candidate, activeRules, preserveExisting = false)
    }

    fun planBulkSort(
        library: List<CategoryMangaCandidate>,
        validCategoryIds: Set<Long>,
        frozenMangaIds: Set<Long> = emptySet(),
        respectManualLocks: Boolean = true,
        skipPinned: Boolean = true,
    ): List<CategoryRouteDecision> {
        if (!loaded) return emptyList()
        val reserved = reservedCategoryId()
        val activeRules = _rulesByCategoryId.value.values.filter {
            it.enabled && it.applyOnBulkSort && it.categoryId in validCategoryIds && it.categoryId != reserved
        }
        if (activeRules.isEmpty()) return emptyList()

        val locked = if (respectManualLocks) _manualLockedIds.value else emptySet()

        return library.mapNotNull { candidate ->
            if (skipPinned && candidate.isPinned) return@mapNotNull null
            if (candidate.mangaId in frozenMangaIds) return@mapNotNull null
            if (candidate.mangaId in locked) return@mapNotNull null
            val decision = evaluateCandidate(candidate, activeRules, preserveExisting = true)
            if (decision.changed) decision else null
        }
    }

    fun markManuallyCategorized(mangaId: Long) {
        if (mangaId <= 0L) return
        synchronized(lock) {
            updateStateLocked(_rulesByCategoryId.value, _manualLockedIds.value + mangaId)
        }
    }

    fun unlockManual(mangaId: Long) {
        synchronized(lock) {
            if (mangaId !in _manualLockedIds.value) return
            updateStateLocked(_rulesByCategoryId.value, _manualLockedIds.value - mangaId)
        }
    }

    fun clearManualLocks() {
        synchronized(lock) {
            if (_manualLockedIds.value.isEmpty()) return
            updateStateLocked(_rulesByCategoryId.value, emptySet())
        }
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        synchronized(lock) {
            if (!loaded) return false
            val cur = _manualLockedIds.value
            if (fromId !in cur) return true
            val next = if (replace) (cur - fromId) + toId else cur + toId
            return updateStateLocked(_rulesByCategoryId.value, next)
        }
    }

    fun exportManualLockedIds(): Set<Long> = _manualLockedIds.value

    fun exportManualLockedIdsStrict(): Set<Long> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _manualLockedIds.value.toSet()
    }

    fun importManualLockedIds(ids: Collection<Long>): Boolean {
        if (ids.isEmpty()) return true
        if (ids.any { it <= 0L }) return false
        synchronized(lock) {
            if (!loaded) return false
            val merged = _manualLockedIds.value + ids
            return merged == _manualLockedIds.value || updateStateLocked(_rulesByCategoryId.value, merged)
        }
    }

    fun exportRules(): List<CategoryAutoRule> = _rulesByCategoryId.value.values.toList()

    fun exportRulesStrict(): List<CategoryAutoRule> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _rulesByCategoryId.value.values.toList()
    }

    // KMK --> Rules and manual locks live in one file. Check both before publishing either.
    fun importRules(rules: List<CategoryAutoRule>, manualLocks: Set<Long> = emptySet()): Boolean {
        if (rules.isEmpty() && manualLocks.isEmpty()) return true
        if (manualLocks.any { it <= 0L }) return false
        synchronized(lock) {
            if (!loaded || rules.map { it.categoryId }.distinct().size != rules.size) return false
            val merged = _rulesByCategoryId.value.toMutableMap()
            for (rule in rules) {
                if (rule.categoryId <= 0L || rule.minRating !in 0..10) return false
                val old = merged[rule.categoryId]
                if (old != null && old != rule) return false
                merged[rule.categoryId] = rule
            }
            val locks = _manualLockedIds.value + manualLocks
            if (merged == _rulesByCategoryId.value && locks == _manualLockedIds.value) return true
            return updateStateLocked(merged, locks)
        }
    }
    // KMK <--

    private fun evaluateCandidate(
        candidate: CategoryMangaCandidate,
        rules: List<CategoryAutoRule>,
        preserveExisting: Boolean,
    ): CategoryRouteDecision {
        val matched = rules.filter { matchesRule(candidate, it) }
        if (matched.isEmpty()) {
            return CategoryRouteDecision(
                mangaId = candidate.mangaId,
                targetCategoryIds = candidate.currentCategoryIds,
                matchedCategoryIds = emptyList(),
                changed = false,
            )
        }

        val matchedIds = matched.map { it.categoryId }.distinct()
        val hasExclusive = matched.any { it.exclusive }

        val target = when {
            hasExclusive -> matched.filter { it.exclusive }.map { it.categoryId }.distinct()
            preserveExisting -> (candidate.currentCategoryIds.filter { it > 0L } + matchedIds).distinct()
            else -> matchedIds
        }

        val currentClean = candidate.currentCategoryIds.filter { it > 0L }.distinct().sorted()
        val targetSorted = target.sorted()

        return CategoryRouteDecision(
            mangaId = candidate.mangaId,
            targetCategoryIds = targetSorted,
            matchedCategoryIds = matchedIds,
            changed = currentClean != targetSorted,
        )
    }

    private fun matchesRule(candidate: CategoryMangaCandidate, rule: CategoryAutoRule): Boolean {
        val hasAnyCondition = rule.includeTags.isNotEmpty() ||
            rule.includeSourceKeywords.isNotEmpty() ||
            rule.statusFilter != CategoryRuleStatusFilter.ANY ||
            rule.minRating > 0
        if (!hasAnyCondition) return false

        // Запрещающие теги имеют абсолютный приоритет
        if (rule.excludeTags.isNotEmpty() && matchesTagList(candidate.genres, rule.excludeTags, useSynonyms = rule.useSynonyms)) {
            return false
        }

        // Проверка статуса
        if (rule.statusFilter != CategoryRuleStatusFilter.ANY && candidate.status != rule.statusFilter) {
            return false
        }

        // Проверка оценки
        if (rule.minRating > 0 && candidate.rating < rule.minRating) {
            return false
        }

        // Если заданы и теги, и источники — достаточно совпадения по одному из них
        val needTagOrSource = rule.includeTags.isNotEmpty() || rule.includeSourceKeywords.isNotEmpty()
        if (needTagOrSource) {
            val tagMatched = matchesTagList(candidate.genres, rule.includeTags, useSynonyms = rule.useSynonyms)
            val normSource = normalize(candidate.sourceName)
            val sourceMatched = rule.includeSourceKeywords.any { kw ->
                val needle = normalize(kw)
                needle.isNotEmpty() && normSource.contains(needle)
            }
            if (!tagMatched && !sourceMatched) return false
        }

        return true
    }

    private fun expandWithSynonyms(rawTag: String): Set<String> {
        val norm = normalize(rawTag)
        if (norm.isEmpty()) return emptySet()
        val result = LinkedHashSet<String>()
        result += norm
        BILINGUAL_SYNONYMS.forEach { group ->
            if (norm in group) result += group
        }
        return result
    }

    private fun matchesTagList(
        mangaGenres: List<String>,
        ruleTags: List<String>,
        useSynonyms: Boolean = true,
    ): Boolean {
        if (ruleTags.isEmpty() || mangaGenres.isEmpty()) return false
        // Разбираем "Навыки / Способности" и "genre:action" на чистые части + целиком
        val mangaTokens = HashSet<String>()
        mangaGenres.forEach { raw ->
            val full = normalize(raw)
            if (full.isNotEmpty()) mangaTokens += full
            raw.split(tagPartSplitRegex).forEach { part ->
                val p = normalize(part)
                if (p.isNotEmpty()) mangaTokens += p
            }
        }
        return ruleTags.any { ruleTag ->
            if (useSynonyms) {
                expandWithSynonyms(ruleTag).any { candidate -> candidate in mangaTokens }
            } else {
                val norm = normalize(ruleTag)
                norm.isNotEmpty() && norm in mangaTokens
            }
        }
    }

    private fun normalize(raw: String): String {
        val normalized = raw.trim()
            .lowercase()
            .replace('ё', 'е')
            .replace(multiSpaceRegex, " ")
        return when (normalized) {
            "+18", "+ 18", "18 +" -> "18+"
            else -> normalized
        }
    }

    // KMK -->
    internal fun restoreWith(batch: PortableRestoreBatch, write: () -> Boolean): Boolean =
        batch.change(lock, { _rulesByCategoryId.value to _manualLockedIds.value }, { updateStateLocked(it.first, it.second) }, write)
    // KMK <--

    private fun updateStateLocked(rules: Map<Long, CategoryAutoRule>, locked: Set<Long>): Boolean {
        if (!saveToDiskLocked(rules, locked)) return false
        _rulesByCategoryId.value = rules.toMap()
        _manualLockedIds.value = locked.toSet()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        try {
            val parsed = json.decodeFromString<CategoryRuleStateFile>(
                AtomicFile(file).readFully().toString(Charsets.UTF_8),
            )
            require(parsed.rules.distinctBy { it.categoryId }.size == parsed.rules.size)
            _rulesByCategoryId.value = parsed.rules
                .filter { it.categoryId > 0L }
                .associateBy { it.categoryId }
            _manualLockedIds.value = parsed.manualLockedMangaIds.filter { it > 0L }.toSet()
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                loaded = true
            } else {
                // KMK -->
                Log.e("TakimiCategoryRules", "Cannot read category rules [${LogPrivacy.failure(e)}]")
                // KMK <--
            }
        } catch (e: Exception) {
            Log.e("TakimiCategoryRules", "Cannot read category rules")
        }
    }

    private fun saveToDiskLocked(rules: Map<Long, CategoryAutoRule>, locked: Set<Long>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        val atomic = AtomicFile(file)
        return try {
            val payload = json.encodeToString(
                CategoryRuleStateFile(
                    rules = rules.values.toList(),
                    manualLockedMangaIds = locked,
                ),
            )
            // KMK -->
            atomic.writeVerified(payload.toByteArray(Charsets.UTF_8)) { loaded = false }
            // KMK <--
            true
        } catch (e: Exception) {
            Log.e("TakimiCategoryRules", "Cannot save category rules")
            false
        }
    }
}
