package eu.kanade.tachiyomi.ui.manga

import androidx.compose.runtime.Immutable
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.MergedSource
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

private const val RADAR_CACHE_TTL_MILLIS = 36L * 60L * 60L * 1000L
private const val RADAR_MAX_SOURCES = 12
private const val RADAR_PER_SOURCE_TIMEOUT_MILLIS = 12_000L
private const val RADAR_REQUEST_DELAY_MILLIS = 750L

@Immutable
@Serializable
data class RadarMatch(
    val mangaId: Long,
    val sourceId: Long,
    val sourceName: String,
    val queryTitle: String,
    val currentMaxChapter: Double,
    val remoteMaxChapter: Double,
    val aheadBy: Int,
    val checkedAtMillis: Long,
)

@Serializable
private data class RadarCacheEntry(
    val checkedAtMillis: Long,
    val match: RadarMatch? = null,
)

class SourceRadar(
    private val preferenceStore: PreferenceStore,
    private val sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
) {
    private val cachePref = preferenceStore.getString(CACHE_PREF_KEY, "{}")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun readCache(): MutableMap<String, RadarCacheEntry> {
        val raw = cachePref.get()
        if (raw.isBlank()) return mutableMapOf()
        return try {
            json.decodeFromString<MutableMap<String, RadarCacheEntry>>(raw)
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    private fun writeCache(map: Map<String, RadarCacheEntry>) {
        val pruned = map.entries
            .sortedByDescending { it.value.checkedAtMillis }
            .take(300)
            .associate { it.key to it.value }
        try {
            cachePref.set(json.encodeToString(pruned))
        } catch (_: Exception) {
            // Игнорируем ошибку сериализации
        }
    }

    fun getCachedMatch(mangaId: Long, maxAgeMillis: Long = RADAR_CACHE_TTL_MILLIS): RadarMatch? {
        val now = System.currentTimeMillis()
        val entry = readCache()[mangaId.toString()] ?: return null
        if ((now - entry.checkedAtMillis) > maxAgeMillis) return null
        return entry.match?.takeIf { it.mangaId == mangaId }
    }

    private fun hasFreshCache(mangaId: Long): Boolean {
        val now = System.currentTimeMillis()
        val entry = readCache()[mangaId.toString()] ?: return false
        return (now - entry.checkedAtMillis) <= RADAR_CACHE_TTL_MILLIS
    }

    private fun saveCache(mangaId: Long, match: RadarMatch?) {
        val now = System.currentTimeMillis()
        val cache = readCache()
        cache[mangaId.toString()] = RadarCacheEntry(
            checkedAtMillis = now,
            match = match,
        )
        writeCache(cache)
    }

    suspend fun scanIfNeeded(
        manga: Manga,
        localChapters: List<Chapter>,
        force: Boolean = false,
    ): RadarMatch? = withIOContext {
        if (manga.isLocal() || manga.source == MERGED_SOURCE_ID) return@withIOContext null
        if (!force && hasFreshCache(manga.id)) {
            return@withIOContext getCachedMatch(manga.id)
        }

        val currentMax = estimateMaxChapter(manga, localChapters)
        val pinnedIds = sourcePreferences.pinnedSources().get()
            .mapNotNull { it.toLongOrNull() }
            .toSet()

        val candidateSources = sourceManager.getOnlineSources()
            .asSequence()
            .filter { src ->
                src.id != manga.source &&
                    src.id != MERGED_SOURCE_ID &&
                    src !is MergedSource
            }
            // Сначала закреплённые источники, затем остальные каталоги
            .sortedBy { src -> if (src.id in pinnedIds) 0 else 1 }
            .distinctBy { it.id }
            .take(RADAR_MAX_SOURCES)
            .toList()

        if (candidateSources.isEmpty()) {
            saveCache(manga.id, null)
            return@withIOContext null
        }

        val searchQueries = buildSearchQueries(manga.ogTitle, manga.title)
        val searchTitle = searchQueries.firstOrNull().orEmpty()
        if (searchTitle.length < 2) {
            saveCache(manga.id, null)
            return@withIOContext null
        }

        val candidateTitles = buildList {
            addAll(searchQueries)
            add(manga.title.trim())
            add(manga.ogTitle.trim())
        }.filter { it.isNotBlank() }.distinct()

        var bestMatch: RadarMatch? = null

        for ((index, candidateSource) in candidateSources.withIndex()) {
            if (index > 0) {
                delay(RADAR_REQUEST_DELAY_MILLIS)
            }

            val remoteMax = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                runCatching {
                    findRemoteMaxChapter(
                        source = candidateSource,
                        searchQueries = searchQueries,
                        expectedTitles = candidateTitles,
                        currentMaxChapter = currentMax,
                    )
                }.getOrNull()
            } ?: continue

            val diff = remoteMax - currentMax
            if (diff >= 1.0 && isSaneChapterJump(currentMax, remoteMax, localChapters.size)) {
                val aheadCount = floor(diff).toInt().coerceAtLeast(1)
                val currentBestAhead = bestMatch?.aheadBy ?: 0
                if (aheadCount > currentBestAhead) {
                    bestMatch = RadarMatch(
                        mangaId = manga.id,
                        sourceId = candidateSource.id,
                        sourceName = candidateSource.name,
                        queryTitle = searchTitle,
                        currentMaxChapter = currentMax,
                        remoteMaxChapter = remoteMax,
                        aheadBy = aheadCount,
                        checkedAtMillis = System.currentTimeMillis(),
                    )
                }
            }
        }

        saveCache(manga.id, bestMatch)
        bestMatch
    }

    private suspend fun findRemoteMaxChapter(
        source: CatalogueSource,
        searchQueries: List<String>,
        expectedTitles: List<String>,
        currentMaxChapter: Double,
    ): Double? {
        var matchedSManga: SManga? = null
        var matchedQuery = searchQueries.firstOrNull().orEmpty()

        for ((qIndex, query) in searchQueries.withIndex()) {
            if (qIndex > 0) {
                delay(350L)
            }
            val page = runCatching {
                source.getSearchManga(page = 1, query = query, filters = FilterList())
            }.getOrNull() ?: continue

            val found = page.mangas.firstOrNull { candidate ->
                titlesMatch(candidate.title, expectedTitles)
            }
            if (found != null) {
                matchedSManga = found
                matchedQuery = query
                break
            }
        }

        val targetManga = matchedSManga ?: return null
        val chapters = source.fetchChapterList(targetManga).toBlocking().firstOrDefault(emptyList())
        if (chapters.isEmpty()) return null

        val titleForParse = targetManga.title.ifBlank { matchedQuery }
        val maxParsed = chapters
            .map { ch ->
                val rawNum = ch.chapter_number.toDouble()
                if (rawNum > 0.0) {
                    rawNum
                } else {
                    ChapterRecognition.parseChapterNumber(
                        mangaTitle = titleForParse,
                        chapterName = ch.name,
                        chapterNumber = null,
                    )
                }
            }
            .filter { num ->
                num > 0.0 &&
                    num < 10_000.0 &&
                    !(num in 2018.0..2030.0 && max(currentMaxChapter, chapters.size.toDouble()) < 250.0)
            }
            .maxOrNull()

        return maxParsed
    }

    private fun estimateMaxChapter(manga: Manga, localChapters: List<Chapter>): Double {
        val parsedMax = localChapters
            .mapNotNull { ch ->
                val num = if (ch.chapterNumber > 0.0) {
                    ch.chapterNumber
                } else {
                    ChapterRecognition.parseChapterNumber(
                        mangaTitle = manga.title,
                        chapterName = ch.name,
                        chapterNumber = null,
                    )
                }
                num.takeIf { it > 0.0 && it < 10_000.0 }
            }
            .maxOrNull()

        return max(parsedMax ?: 0.0, localChapters.size.toDouble())
    }

    private fun isSaneChapterJump(
        currentMax: Double,
        remoteMax: Double,
        localChapterCount: Int,
    ): Boolean {
        if (remoteMax <= currentMax) return false
        val diff = remoteMax - currentMax
        if (diff > 300.0 && max(currentMax, localChapterCount.toDouble()) < 100.0) {
            return false
        }
        return abs(diff) >= 1.0
    }

    private fun titlesMatch(candidateTitle: String, expectedTitles: List<String>): Boolean {
        val candNorm = normalizeTitle(candidateTitle)
        if (candNorm.length < 2) return false

        return expectedTitles.any { expected ->
            val expNorm = normalizeTitle(expected)
            if (expNorm.length < 2) return@any false
            candNorm == expNorm ||
                (expNorm.length >= 5 && candNorm.contains(expNorm)) ||
                (candNorm.length >= 5 && expNorm.contains(candNorm))
        }
    }

    private fun buildSearchQueries(ogTitle: String, localTitle: String): List<String> {
        val raw = listOf(ogTitle, localTitle)
            .map { it.trim() }
            .filter { it.length >= 2 }

        val expanded = buildList {
            for (title in raw) {
                add(title)
                val noBrackets = title
                    .replace(Regex("""\([^)]*\)|\[[^\]]*]|\{[^}]*}"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (noBrackets.length >= 2) {
                    add(noBrackets)
                }
                val beforeSep = noBrackets
                    .split(" / ", " | ", " — ", " - ")
                    .firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (beforeSep.length >= 4) {
                    add(beforeSep)
                }
            }
        }

        val seenNorm = mutableSetOf<String>()
        return expanded.filter { query ->
            val norm = normalizeTitle(query)
            norm.length >= 2 && seenNorm.add(norm)
        }.take(3)
    }

    private fun normalizeTitle(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
    }

    companion object {
        const val CACHE_PREF_KEY = "takimisu_source_radar_cache_v1"

        private val cacheJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun extractAheadMangaIds(
            rawJson: String,
            maxAgeMillis: Long = RADAR_CACHE_TTL_MILLIS,
        ): Set<Long> {
            if (rawJson.isBlank()) return emptySet()
            val now = System.currentTimeMillis()
            val parsed: Map<String, RadarCacheEntry> = try {
                cacheJson.decodeFromString(rawJson)
            } catch (_: Exception) {
                return emptySet()
            }

            return parsed.values
                .asSequence()
                .filter { entry ->
                    (now - entry.checkedAtMillis) <= maxAgeMillis &&
                        (entry.match?.aheadBy ?: 0) >= 1
                }
                .mapNotNull { it.match?.mangaId }
                .toSet()
        }
    }
}
