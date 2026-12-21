package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.category.model.Category
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

const val SMART_SHELF_ID_START = -10_000L

fun isSmartShelfCategory(categoryId: Long): Boolean = categoryId <= SMART_SHELF_ID_START

fun isVirtualLibraryCategory(categoryId: Long): Boolean =
    isSmartShelfCategory(categoryId) || categoryId == -9901L || categoryId == -9902L

@Serializable
enum class SmartShelfStatus(val label: String) {
    ANY("Любой"),
    ONGOING("Выходит"),
    COMPLETED("Завершено"),
    HIATUS_OR_CANCELLED("Пауза / Отмена"),
}

@Serializable
enum class SmartShelfSort(val label: String) {
    LIBRARY_DEFAULT("Как в библиотеке"),
    UNREAD_DESC("Больше непрочит."),
    UNREAD_ASC("Меньше непрочит."),
    LAST_READ_DESC("Недавно читал"),
    LAST_READ_ASC("Давно не открывал"),
    TOTAL_CHAPTERS_ASC("Короче сначала"),
    LAST_UPDATE_DESC("Свежие обновления"),
    TITLE_ASC("По алфавиту"),
    RATING_DESC("По оценке ★"),
}

@Serializable
data class SmartShelfRule(
    val id: Long,
    val name: String,
    val enabled: Boolean = true,
    val hideWhenEmpty: Boolean = false,
    val minUnread: Int? = null,
    val maxUnread: Int? = null,
    val minDaysSinceLastRead: Int? = null,
    val maxDaysSinceLastRead: Int? = null,
    val minTotalChapters: Int? = null,
    val maxTotalChapters: Int? = null,
    val statusFilter: SmartShelfStatus = SmartShelfStatus.ANY,
    val onlyStarted: Boolean = false,
    val onlyDownloaded: Boolean = false,
    val onlyBookmarked: Boolean = false,
    val onlyRadarAhead: Boolean = false,
    val maxDaysSinceUpdated: Int? = null,
    val sourceLanguages: String = "",
    val includeGenres: String = "",
    val excludeGenres: String = "",
    val minRating: Int? = null,
    val sortMode: SmartShelfSort = SmartShelfSort.LIBRARY_DEFAULT,
)

object SmartShelfStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun defaultShelves(): List<SmartShelfRule> = listOf(
        SmartShelfRule(
            id = SMART_SHELF_ID_START - 1,
            name = "Накопилось",
            enabled = true,
            minUnread = 5,
            minDaysSinceLastRead = 14,
            sortMode = SmartShelfSort.LIBRARY_DEFAULT,
        ),
        SmartShelfRule(
            id = SMART_SHELF_ID_START - 2,
            name = "Почти дочитано",
            enabled = true,
            minUnread = 1,
            maxUnread = 5,
            onlyStarted = true,
            sortMode = SmartShelfSort.LIBRARY_DEFAULT,
        ),
        SmartShelfRule(
            id = SMART_SHELF_ID_START - 3,
            name = "Забытые",
            enabled = true,
            minUnread = 1,
            minDaysSinceLastRead = 30,
            onlyStarted = true,
            sortMode = SmartShelfSort.LIBRARY_DEFAULT,
        ),
        SmartShelfRule(
            id = SMART_SHELF_ID_START - 4,
            name = "На выходные",
            enabled = true,
            minUnread = 1,
            maxTotalChapters = 60,
            statusFilter = SmartShelfStatus.COMPLETED,
            sortMode = SmartShelfSort.LIBRARY_DEFAULT,
        ),
        SmartShelfRule(
            id = SMART_SHELF_ID_START - 5,
            name = "Офлайн в дорогу",
            enabled = false,
            minUnread = 1,
            onlyDownloaded = true,
            sortMode = SmartShelfSort.LIBRARY_DEFAULT,
        ),
    )

    fun parse(raw: String): List<SmartShelfRule> {
        if (raw.isBlank()) return defaultShelves()
        return try {
            json.decodeFromString<List<SmartShelfRule>>(raw)
                .filter { isSmartShelfCategory(it.id) && it.name.isNotBlank() }
                .distinctBy { it.id }
        } catch (_: Exception) {
            defaultShelves()
        }
    }

    fun serialize(shelves: List<SmartShelfRule>): String {
        return json.encodeToString(shelves)
    }
}

private const val DAY_MILLIS = 86_400_000L

private fun normalizeEpochMillis(timestamp: Long): Long {
    return if (timestamp in 1L..9_999_999_999L) timestamp * 1000L else timestamp
}

private val SMART_SHELF_TAG_SPLIT_REGEX = Regex("[/,:|]+")

private val SMART_SHELF_TAG_SPACE_REGEX = Regex("""\s+""")

private fun normalizeSmartShelfTag(raw: String): String {
    val normalized = raw.trim().lowercase().replace('ё', 'е')
        .replace(SMART_SHELF_TAG_SPACE_REGEX, " ")
    return when (normalized) {
        "+18", "+ 18", "18 +" -> "18+"
        else -> normalized
    }
}

private fun parseTags(raw: String): List<String> {
    return raw.split(',', ';')
        .map(::normalizeSmartShelfTag)
        .filter { it.isNotEmpty() }
}

private fun matchesSmartShelf(
    item: LibraryItem,
    rule: SmartShelfRule,
    nowMillis: Long,
    aheadMangaIds: Set<Long> = emptySet(),
    downloadedCount: (LibraryItem) -> Long,
): Boolean {
    if (listOfNotNull(
            rule.minUnread,
            rule.maxUnread,
            rule.minTotalChapters,
            rule.maxTotalChapters,
            rule.minDaysSinceLastRead,
            rule.maxDaysSinceLastRead,
            rule.maxDaysSinceUpdated,
        ).any { it < 0 }
    ) {
        return false
    }
    val lm = item.libraryManga
    val manga = lm.manga
    val unread = lm.unreadCount
    val total = lm.totalChapters
    // KMK --> A bookmark filter can hide unread chapters without a single page being read.
    val started = lm.hasStarted
    // KMK <--

    if (rule.minUnread != null && unread < rule.minUnread) return false
    if (rule.maxUnread != null && unread > rule.maxUnread) return false
    if (rule.minTotalChapters != null && total < rule.minTotalChapters) return false
    if (rule.maxTotalChapters != null && total > rule.maxTotalChapters) return false
    if (rule.onlyStarted && !started) return false
    if (rule.onlyBookmarked && !lm.hasBookmarks) return false
    if (rule.onlyDownloaded && !manga.isLocal()) {
        val dlCount = downloadedCount(item)
        if (dlCount <= 0L) return false
    }
    if (rule.onlyRadarAhead && manga.id !in aheadMangaIds) return false
    if (rule.minRating != null) {
        val rating = TakimiMetadataStore.getRating(manga.id)
        if (rating < rule.minRating) return false
    }
    if (rule.maxDaysSinceUpdated != null) {
        val updatedAt = maxOf(
            normalizeEpochMillis(lm.latestUpload),
            normalizeEpochMillis(lm.chapterFetchedAt),
        )
        if (updatedAt !in 1L..nowMillis) return false
        val daysAgo = (nowMillis - updatedAt) / DAY_MILLIS
        if (daysAgo > rule.maxDaysSinceUpdated) return false
    }
    if (rule.sourceLanguages.isNotBlank()) {
        val allowedLangs = rule.sourceLanguages
            .split(',', ';', ' ')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        if (allowedLangs.isNotEmpty() && item.sourceLanguage.lowercase() !in allowedLangs) {
            return false
        }
    }

    val statusInt = manga.status.toInt()
    when (rule.statusFilter) {
        SmartShelfStatus.ANY -> Unit
        SmartShelfStatus.ONGOING -> if (statusInt != SManga.ONGOING) return false
        SmartShelfStatus.COMPLETED -> {
            if (statusInt != SManga.COMPLETED && statusInt != SManga.PUBLISHING_FINISHED) return false
        }
        SmartShelfStatus.HIATUS_OR_CANCELLED -> {
            if (statusInt != SManga.ON_HIATUS && statusInt != SManga.CANCELLED) return false
        }
    }

    val lastReadMs = normalizeEpochMillis(lm.lastRead)
    val dateAddedMs = normalizeEpochMillis(manga.dateAdded)
    val referenceTime = if (lastReadMs > 0L) lastReadMs else dateAddedMs

    if (rule.minDaysSinceLastRead != null) {
        val thresholdMs = rule.minDaysSinceLastRead.toLong() * DAY_MILLIS
        if (referenceTime !in 1L..nowMillis || (nowMillis - referenceTime) < thresholdMs) return false
    }

    if (rule.maxDaysSinceLastRead != null) {
        val thresholdMs = rule.maxDaysSinceLastRead.toLong() * DAY_MILLIS
        if (lastReadMs !in 1L..nowMillis || (nowMillis - lastReadMs) > thresholdMs) return false
    }

    val includeTags = parseTags(rule.includeGenres)
    val excludeTags = parseTags(rule.excludeGenres)
    if (includeTags.isNotEmpty() || excludeTags.isNotEmpty()) {
        val genreTokens = HashSet<String>()
        manga.genre.orEmpty().forEach { raw ->
            val full = normalizeSmartShelfTag(raw)
            if (full.isNotEmpty()) genreTokens += full
            raw.split(SMART_SHELF_TAG_SPLIT_REGEX).forEach { part ->
                val p = normalizeSmartShelfTag(part)
                if (p.isNotEmpty()) genreTokens += p
            }
        }
        if (includeTags.isNotEmpty() && includeTags.none { tag -> tag in genreTokens }) {
            return false
        }
        if (excludeTags.isNotEmpty() && excludeTags.any { tag -> tag in genreTokens }) {
            return false
        }
    }

    return true
}

private fun sortSmartShelfItems(
    items: List<LibraryItem>,
    sortMode: SmartShelfSort,
): List<LibraryItem> {
    return when (sortMode) {
        SmartShelfSort.LIBRARY_DEFAULT -> items
        SmartShelfSort.UNREAD_DESC -> items.sortedWith(
            compareByDescending<LibraryItem> { it.libraryManga.unreadCount }
                .thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.UNREAD_ASC -> items.sortedWith(
            compareBy<LibraryItem> { it.libraryManga.unreadCount }
                .thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.LAST_READ_DESC -> items.sortedWith(
            compareByDescending<LibraryItem> { normalizeEpochMillis(it.libraryManga.lastRead) }
                .thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.LAST_READ_ASC -> items.sortedWith(
            compareBy<LibraryItem> {
                val lr = normalizeEpochMillis(it.libraryManga.lastRead)
                if (lr == 0L) Long.MAX_VALUE else lr
            }.thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.TOTAL_CHAPTERS_ASC -> items.sortedWith(
            compareBy<LibraryItem> { it.libraryManga.totalChapters }
                .thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.LAST_UPDATE_DESC -> items.sortedWith(
            compareByDescending<LibraryItem> {
                maxOf(
                    normalizeEpochMillis(it.libraryManga.latestUpload),
                    normalizeEpochMillis(it.libraryManga.chapterFetchedAt),
                )
            }.thenBy { it.libraryManga.manga.title.lowercase() },
        )
        SmartShelfSort.TITLE_ASC -> items.sortedBy { it.libraryManga.manga.title.lowercase() }
        SmartShelfSort.RATING_DESC -> items.sortedWith(
            compareByDescending<LibraryItem> { TakimiMetadataStore.getRating(it.libraryManga.manga.id) }
                .thenBy { it.libraryManga.manga.title.lowercase() },
        )
    }
}

fun buildSmartShelvesMap(
    items: List<LibraryItem>,
    shelvesJson: String,
    aheadMangaIds: Set<Long> = emptySet(),
    defaultFlags: Long = 0L,
): Map<Category, List<Long>> {
    val nowMillis = System.currentTimeMillis()
    val shelves = SmartShelfStore.parse(shelvesJson)
    val result = LinkedHashMap<Category, List<Long>>()
    val uniqueItems = items.distinctBy { it.id }
    val downloadCounts = mutableMapOf<Long, Long>()
    fun downloadedCount(item: LibraryItem): Long = downloadCounts.getOrPut(item.id) {
        if (item.downloadCount >= 0L) {
            item.downloadCount
        } else {
            Injekt.get<DownloadManager>().getDownloadCount(item.libraryManga.manga).toLong()
        }
    }

    shelves.forEachIndexed { index, rule ->
        if (!rule.enabled) return@forEachIndexed
        val matched = uniqueItems.filter { matchesSmartShelf(it, rule, nowMillis, aheadMangaIds, ::downloadedCount) }
        if (rule.hideWhenEmpty && matched.isEmpty()) return@forEachIndexed

        val sortedIds = sortSmartShelfItems(matched, rule.sortMode).map { it.id }
        val category = Category(
            id = rule.id,
            name = "✦ ${rule.name}",
            order = 10_000L + index.toLong(),
            flags = defaultFlags,
            hidden = false,
        )
        result[category] = sortedIds
    }

    return result
}

fun applySmartShelvesSort(
    grouped: Map<Category, List<Long>>,
    favoritesById: Map<Long, LibraryItem>,
    shelvesJson: String,
): Map<Category, List<Long>> {
    val ruleById = SmartShelfStore.parse(shelvesJson).associateBy { it.id }
    return grouped.mapValues { (category, ids) ->
        if (!isSmartShelfCategory(category.id)) return@mapValues ids
        val rule = ruleById[category.id] ?: return@mapValues ids
        if (rule.sortMode == SmartShelfSort.LIBRARY_DEFAULT) return@mapValues ids
        val items = ids.mapNotNull { favoritesById[it] }
        sortSmartShelfItems(items, rule.sortMode).map { it.id }
    }
}
