package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.flow.first
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.GetLibraryUpdateErrorMessages
import android.content.Context
import java.io.File
import java.io.IOException

import kotlinx.coroutines.CancellationException

import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

import android.app.Application
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder

import java.util.concurrent.ConcurrentHashMap

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetLibraryManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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
private const val RADAR_PER_SOURCE_TIMEOUT_MILLIS = 20_000L
private const val RADAR_REQUEST_DELAY_MILLIS = 750L

@Immutable
@Serializable
data class RadarAlternative(
    val sourceId: Long,
    val sourceName: String,
    val remoteMaxChapter: Double,
    val aheadBy: Int,
    val remoteUrl: String = "",
    val remoteTitle: String = "",
    val remoteThumbnailUrl: String? = null,
)

enum class RadarErrorCategory {
    URL_OR_404,
    DEAD_OR_MISSING_SOURCE,
    TEMPORARY_OR_AUTH,
}

@Immutable
data class RadarRepairCandidate(
    val sourceId: Long,
    val sourceName: String,
    val remoteUrl: String,
    val remoteTitle: String,
    val remoteThumbnailUrl: String?,
    val remoteMaxChapter: Double,
    val isSameSourceUrlFix: Boolean,
)

@Serializable
data class TakimiSuConfigBackup(
    val version: Int = 1,
    val smartShelvesJson: String = "",
    val autoScan: Boolean = true,
    val maxSources: Int = 12,
    val sameLangOnly: Boolean = true,
    val autoAfterUpdate: Boolean = false,
    val notifyBatch: Boolean = true,
    val showBadge: Boolean = true,
    val ignoredMangaIds: Set<String> = emptySet(),
    val mangaNotes: Map<String, String> = emptyMap(),
    val pinnedMangaIds: Set<String> = emptySet(),
    val mangaRatings: Map<String, Int> = emptyMap(),
    val customRadarQueries: Map<String, String> = emptyMap(),
    val priorityRadarSources: String = "",
    val scanPresets: Map<String, String> = emptyMap(),
    val mangaAutoScrollSpeeds: Map<String, Float> = emptyMap(),
    val ignoredSourceIds: Set<String> = emptySet(),
)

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
    val remoteUrl: String = "",
    val remoteTitle: String = "",
    val remoteThumbnailUrl: String? = null,
    val alternatives: List<RadarAlternative> = emptyList(),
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
    private val autoScanPref = preferenceStore.getBoolean(AUTO_SCAN_PREF_KEY, true)
    private val maxSourcesPref = preferenceStore.getInt(MAX_SOURCES_PREF_KEY, RADAR_MAX_SOURCES)
    private val sameLangOnlyPref = preferenceStore.getBoolean(SAME_LANG_ONLY_PREF_KEY, true)
    private val ignoredMangaPref = preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet())
    private val ignoredSourcesPref = preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet())

    fun isMangaIgnored(mangaId: Long): Boolean = mangaId.toString() in ignoredMangaPref.get()

    fun isAutoScanEnabled(): Boolean = autoScanPref.get()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun readCache(): MutableMap<String, RadarCacheEntry> {
        return readCacheEntries(preferenceStore).toMutableMap()
    }

    private fun writeCache(map: Map<String, RadarCacheEntry>) {
        val pruned = map.entries
            .sortedByDescending { it.value.checkedAtMillis }
            .take(350)
            .associate { it.key to it.value }
        writeCacheEntries(pruned, preferenceStore)
    }

    fun getCachedMatch(mangaId: Long, maxAgeMillis: Long = RADAR_CACHE_TTL_MILLIS): RadarMatch? {
        val now = System.currentTimeMillis()
        val entry = readCache()[mangaId.toString()] ?: return null
        if ((now - entry.checkedAtMillis) > maxAgeMillis) return null
        return entry.match?.takeIf { it.mangaId == mangaId }
    }

    fun hasFreshCache(mangaId: Long): Boolean {
        val now = System.currentTimeMillis()
        val entry = readCache()[mangaId.toString()] ?: return false
        return (now - entry.checkedAtMillis) <= RADAR_CACHE_TTL_MILLIS
    }

    private fun saveCache(mangaId: Long, match: RadarMatch?) {
        synchronized(cacheIoLock) {
            val now = System.currentTimeMillis()
            val cache = readCache()
            cache[mangaId.toString()] = RadarCacheEntry(
                checkedAtMillis = now,
                match = match,
            )
            writeCache(cache)
            refreshAheadMapFromEntries(cache)
        }
    }

    suspend fun scanIfNeeded(
        manga: Manga,
        localChapters: List<Chapter>,
        force: Boolean = false,
        replacementMode: Boolean = false,
    ): RadarMatch? = withIOContext {
        if (manga.isLocal() || manga.source == MERGED_SOURCE_ID) return@withIOContext null
        val detectedErrMsg = detectUpdateErrorForManga(manga.id)
        val detectedCategory = detectedErrMsg?.let { classifyErrorMessage(it) }
        val effectiveReplacement = replacementMode ||
            detectedCategory == RadarErrorCategory.URL_OR_404 ||
            detectedCategory == RadarErrorCategory.DEAD_OR_MISSING_SOURCE
        val allowSameSourceFix = detectedCategory == RadarErrorCategory.URL_OR_404

        if (!force && !effectiveReplacement && hasFreshCache(manga.id)) {
            return@withIOContext getCachedMatch(manga.id)
        }

        val isCompletedAndRead = (
            manga.status.toInt() == SManga.COMPLETED ||
                manga.status.toInt() == SManga.PUBLISHING_FINISHED
            ) && localChapters.isNotEmpty() && localChapters.all { it.read }
        if (!force && !effectiveReplacement && isCompletedAndRead) {
            return@withIOContext null
        }

        if (!force && isMangaIgnored(manga.id)) {
            return@withIOContext null
        }
        if (force && isMangaIgnored(manga.id)) {
            unignoreManga(manga.id, preferenceStore)
        }

        val currentMax = estimateMaxChapter(manga, localChapters)
        val localMissingCount = countMissingChapters(localChapters)
        val localLogicalCount = estimateLocalLogicalCount(manga, localChapters)
        val pinnedIds = sourcePreferences.pinnedSources().get()
            .mapNotNull { it.toLongOrNull() }
            .toSet()
        val disabledSources = sourcePreferences.disabledSources().get()
        val priorityTokens = getPrioritySourceTokens(preferenceStore)

        val librarySourceCounts = runCatching {
            Injekt.get<GetLibraryManga>().await()
                .groupingBy { it.manga.source }
                .eachCount()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyMap())

        val currentLang = sourceManager.get(manga.source)?.lang?.lowercase()?.takeIf { it.isNotBlank() && it != "all" }
        val sameLangOnly = sameLangOnlyPref.get()
        val ignoredSources = ignoredSourcesPref.get()

        val candidateSources = sourceManager.getOnlineSources()
            .asSequence()
            .filter { src ->
                val langMatches = !sameLangOnly ||
                    currentLang == null ||
                    src.lang.lowercase() == currentLang ||
                    src.lang.lowercase() == "all"
                val srcIdStr = src.id.toString()
                (allowSameSourceFix || src.id != manga.source) &&
                    src.id != MERGED_SOURCE_ID &&
                    src !is MergedSource &&
                    langMatches &&
                    srcIdStr !in disabledSources &&
                    srcIdStr !in ignoredSources &&
                    (force || allowSameSourceFix || !isSourceInCooldown(src.id))
            }
            // Сначала починка URL на том же сайте, затем приоритетные, затем закреплённые и популярные в библиотеке
            .sortedWith(
                compareBy<CatalogueSource> { src -> if (allowSameSourceFix && src.id == manga.source) 0 else 1 }
                    .thenBy { src -> priorityRankForSourceName(src.name, priorityTokens) }
                    .thenBy { src -> if (src.id in pinnedIds) 0 else 1 }
                    .thenByDescending { src -> librarySourceCounts[src.id] ?: 0 }
                    .thenBy { src -> src.name.lowercase() },
            )
            .distinctBy { it.id }
            .take(maxSourcesPref.get().coerceIn(1, 30))
            .toList()

        if (candidateSources.isEmpty()) {
            setStatus(
                manga.id,
                "Нет других активных источников (язык: ${currentLang ?: "любой"}). Проверьте настройки Радара.",
            )
            saveCache(manga.id, null)
            return@withIOContext null
        }

        val customRadarQuery = TakimiMetadataStore.getRadarQuery(manga.id)
        val altTitles = buildList {
            if (customRadarQuery.isNotBlank()) add(customRadarQuery)
            addAll(extractAltTitlesFromDescription(manga.description))
        }.distinct()
        val baseSearchQueries = buildSearchQueries(manga.ogTitle, manga.title, altTitles)
        val searchQueries = if (customRadarQuery.isNotBlank()) {
            val noYo = customRadarQuery.replace('ё', 'е').replace('Ё', 'Е')
            (listOf(noYo, customRadarQuery) + baseSearchQueries).distinct().take(6)
        } else {
            baseSearchQueries
        }
        val searchTitle = searchQueries.firstOrNull().orEmpty()
        if (searchTitle.length < 2) {
            setStatus(manga.id, "Слишком короткое название для поиска")
            saveCache(manga.id, null)
            return@withIOContext null
        }

        val candidateTitles = buildList {
            addAll(searchQueries)
            addAll(altTitles)
            add(manga.title.trim())
            add(manga.ogTitle.trim())
        }.filter { it.isNotBlank() }.distinct()

        val previewNames = candidateSources.take(3).joinToString(", ") { it.name }
        setStatus(manga.id, "Проверяю ${candidateSources.size} ист. ($previewNames...)")

        var bestMatch: RadarMatch? = null
        val foundAlternatives = mutableListOf<RadarAlternative>()
        var checkedSources = 0
        var matchedSources = 0
        var failedSources = 0
        var highestRemoteSeen = 0.0
        val matchedDetails = mutableListOf<String>()
        val emptyDetails = mutableListOf<String>()
        val errorDetails = mutableListOf<String>()

        val orderedCandidates = candidateSources
        for (batch in orderedCandidates.chunked(2)) {
            if (!effectiveReplacement && priorityTokens.isNotEmpty() && bestMatch != null) {
                val allNonPriority = batch.all { priorityRankForSourceName(it.name, priorityTokens) == Int.MAX_VALUE }
                if (allNonPriority) break
            }
            val batchResults = coroutineScope {
                batch.map { candidateSource ->
                    async {
                        var errorReason: String? = null
                        var completedNormally = false
                        val remoteHit = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                            try {
                                val res = findRemoteMaxChapter(
                                    source = candidateSource,
                                    searchQueries = searchQueries,
                                    expectedTitles = candidateTitles,
                                    currentMaxChapter = currentMax,
                                    altTitles = altTitles,
                                    excludeUrl = if (candidateSource.id == manga.source) manga.url else null,
                                )
                                completedNormally = true
                                res
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                errorReason = shortErrorLabel(e)
                                null
                            }
                        }
                        if (!completedNormally && errorReason == null) {
                            errorReason = "Таймаут"
                        }
                        Triple(candidateSource, errorReason, remoteHit)
                    }
                }.awaitAll()
            }

            for ((candidateSource, errorReason, remoteHit) in batchResults) {
                checkedSources++
                if (errorReason != null) {
                    failedSources++
                    if (errorDetails.size < 4) {
                        errorDetails.add("${candidateSource.name} ($errorReason)")
                    }
                    recordSourceFailure(candidateSource.id, candidateSource.name, errorReason)
                    continue
                } else {
                    recordSourceSuccess(candidateSource.id)
                }
                if (remoteHit == null) {
                    if (emptyDetails.size < 4) {
                        emptyDetails.add(candidateSource.name)
                    }
                    continue
                }
                matchedSources++
                val (remoteMax, remoteLogicalCount, remoteSManga) = remoteHit
                if (remoteMax > highestRemoteSeen) {
                    highestRemoteSeen = remoteMax
                }
                if (matchedDetails.size < 4) {
                    val chStr = if (remoteMax % 1.0 == 0.0) remoteMax.toInt().toString() else remoteMax.toString()
                    matchedDetails.add("${candidateSource.name} ($chStr)")
                }

                val diff = remoteMax - currentMax
                val isSameSourceFix = allowSameSourceFix && candidateSource.id == manga.source && remoteSManga.url != manga.url
                val normalAheadHit = diff >= 1.0 && isSaneChapterJump(currentMax, remoteMax, localChapters.size)
                val gapFillHit = localMissingCount > 0 &&
                    remoteLogicalCount > localLogicalCount &&
                    remoteMax >= currentMax - 0.5 &&
                    (diff < 1.0 || isSaneChapterJump(currentMax, remoteMax, localChapters.size))
                val replacementHit = effectiveReplacement && remoteMax > 0.0 && (
                    isSameSourceFix ||
                        currentMax <= 0.0 ||
                        (remoteMax >= currentMax * 0.75 && (diff < 1.0 || isSaneChapterJump(currentMax, remoteMax, localChapters.size)))
                    )
                if (normalAheadHit || gapFillHit || replacementHit) {
                    val aheadCount = if (diff >= 1.0) floor(diff).toInt().coerceAtLeast(1) else 0
                    val displaySourceName = when {
                        isSameSourceFix -> "${candidateSource.name} (новый URL)"
                        gapFillHit && aheadCount == 0 -> "${candidateSource.name} (без пропусков: $remoteLogicalCount гл.)"
                        aheadCount == 0 -> "${candidateSource.name} (замена)"
                        else -> candidateSource.name
                    }
                    foundAlternatives.add(
                        RadarAlternative(
                            sourceId = candidateSource.id,
                            sourceName = displaySourceName,
                            remoteMaxChapter = remoteMax,
                            aheadBy = aheadCount,
                            remoteUrl = remoteSManga.url,
                            remoteTitle = remoteSManga.title.ifBlank { searchTitle },
                            remoteThumbnailUrl = remoteSManga.thumbnail_url,
                        ),
                    )
                    val prevBest = bestMatch
                    val isBetter = prevBest == null ||
                        (isSameSourceFix && prevBest.sourceId != manga.source && remoteMax >= currentMax - 0.5) ||
                        (!isSameSourceFix && prevBest.sourceId != manga.source && aheadCount > prevBest.aheadBy) ||
                        (aheadCount == prevBest.aheadBy && remoteMax > prevBest.remoteMaxChapter)
                    if (isBetter) {
                        bestMatch = RadarMatch(
                            mangaId = manga.id,
                            sourceId = candidateSource.id,
                            sourceName = displaySourceName,
                            queryTitle = searchTitle,
                            currentMaxChapter = currentMax,
                            remoteMaxChapter = remoteMax,
                            aheadBy = aheadCount,
                            checkedAtMillis = System.currentTimeMillis(),
                            remoteUrl = remoteSManga.url,
                            remoteTitle = remoteSManga.title.ifBlank { searchTitle },
                            remoteThumbnailUrl = remoteSManga.thumbnail_url,
                        )
                    }
                }
            }

            if (bestMatch == null) {
                setStatus(
                    manga.id,
                    "Проверено $checkedSources/${candidateSources.size} ист. (совпадений: $matchedSources)...",
                )
            }
        }

        val topAlternatives = foundAlternatives
            .distinctBy { it.sourceId }
            .sortedWith(
                compareByDescending<RadarAlternative> { it.aheadBy }
                    .thenByDescending { it.remoteMaxChapter },
            )
            .take(3)
        if (bestMatch != null && topAlternatives.isNotEmpty()) {
            bestMatch = bestMatch.copy(alternatives = topAlternatives)
        }

        if (bestMatch != null) {
            setStatus(manga.id, null)
        } else {
            val localStr = if (currentMax % 1.0 == 0.0) currentMax.toInt().toString() else currentMax.toString()
            val remoteInfo = if (highestRemoteSeen > 0.0) {
                val remStr = if (highestRemoteSeen % 1.0 == 0.0) highestRemoteSeen.toInt().toString() else highestRemoteSeen.toString()
                ", макс: гл. $remStr (у вас: $localStr)"
            } else {
                ""
            }
            val errInfo = if (failedSources > 0) ", недоступно: $failedSources" else ""
            val gapInfo = if (localMissingCount > 0) ", пропущено: $localMissingCount гл." else ""
            val brokenPrefix = if (effectiveReplacement) "Источник с ошибкой — замен не найдено. " else ""
            val summaryLine = "${brokenPrefix}Проверено: $checkedSources ист., совпадений: $matchedSources$remoteInfo$gapInfo$errInfo"
            val extraParts = buildList {
                if (matchedDetails.isNotEmpty()) add("Найдено: ${matchedDetails.joinToString(", ")}")
                if (emptyDetails.isNotEmpty()) add("Пусто: ${emptyDetails.joinToString(", ")}")
                if (errorDetails.isNotEmpty()) add("Ошибки: ${errorDetails.joinToString(", ")}")
            }
            val fullStatus = if (extraParts.isNotEmpty()) {
                "$summaryLine\n${extraParts.joinToString(" | ")}"
            } else {
                summaryLine
            }
            setStatus(manga.id, fullStatus)
        }

        saveCache(manga.id, bestMatch)
        bestMatch
    }

    private fun shortErrorLabel(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("403") || msg.contains("Cloudflare", ignoreCase = true) -> "403/CF"
            msg.contains("429") -> "429 лимит"
            msg.contains("404") -> "404"
            msg.contains("500") || msg.contains("502") || msg.contains("503") || msg.contains("522") -> "5xx"
            msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) -> "Таймаут"
            msg.contains("Unable to resolve host", ignoreCase = true) -> "Нет сети/DNS"
            msg.contains("SSL", ignoreCase = true) || msg.contains("Cert", ignoreCase = true) -> "SSL"
            else -> e::class.simpleName?.removeSuffix("Exception")?.take(14) ?: "Ошибка"
        }
    }

    private suspend fun <T> retryOnceOnIoError(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val isHttpStatus = msg.contains("403") || msg.contains("404") || msg.contains("429") ||
                msg.contains("Cloudflare", ignoreCase = true)
            if (isHttpStatus) throw e
            delay(750L)
            block()
        }
    }

    private fun extractSeasonKey(chapterName: String): String {
        val low = chapterName.lowercase()
        val m = Regex("(?:том|т\\.|vol\\.?|volume|сезон|season|часть|part|арка|arc|книга|book)\\s*([0-9]+)|^\\s*([0-9]+)\\s*\\.\\s*(?:глава|гл\\.|ch\\.|chapter)").find(low)
        return m?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun estimateLogicalChapterCount(chapters: List<Pair<String, Double>>): Int {
        if (chapters.isEmpty()) return 0
        val keys = chapters.mapNotNull { (name, num) ->
            if (num > 0.0 && num < 10_000.0) {
                val season = extractSeasonKey(name)
                "$season:${num.toInt()}:${((num - num.toInt()) * 10).toInt()}"
            } else {
                null
            }
        }.distinct()
        return keys.size
    }

    private fun isLikelyWrongEdition(candidateTitle: String, expectedTitles: List<String>): Boolean {
        val candLow = candidateTitle.lowercase()
        val expLow = expectedTitles.joinToString(" ").lowercase()
        val legacyMarkers = listOf("(manga)", "(манга)", "fan-comic", "fan comic", "фан-комикс", "додзинси", "doujinshi", "(novel)", "(новелла)", "ранобэ")
        if (legacyMarkers.any { marker -> candLow.contains(marker) && !expLow.contains(marker) }) {
            return true
        }
        val candTags = extractEditionTags(candidateTitle)
        val expTags = expectedTitles.flatMap { extractEditionTags(it) }.toSet()
        return candTags != expTags
    }

    private suspend fun findRemoteMaxChapter(
        source: CatalogueSource,
        searchQueries: List<String>,
        expectedTitles: List<String>,
        currentMaxChapter: Double,
        altTitles: List<String> = emptyList(),
        excludeUrl: String? = null,
    ): Triple<Double, Int, SManga>? {
        var matchedSManga: SManga? = null
        var matchedQuery = searchQueries.firstOrNull().orEmpty()
        val altNormSet = altTitles.map { normalizeTitle(it) }.filter { it.length >= 4 }.toSet()
        val expectedStems = expectedTitles
            .flatMap { extractStems(normalizeTitle(it)) }
            .filter { it.length >= 5 }
            .toSet()

        var lastError: Throwable? = null
        var anyQuerySucceeded = false
        val filters = runCatching { source.getFilterList() }.getOrElse { FilterList() }

        for ((qIndex, query) in searchQueries.withIndex()) {
            if (qIndex > 0) {
                delay(250L)
            }
            val page = try {
                retryOnceOnIoError {
                    source.getSearchManga(page = 1, query = query, filters = filters)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                continue
            }
            anyQuerySucceeded = true
            val validMangas = page.mangas.filterNot { (excludeUrl != null && it.url == excludeUrl) || isLikelyWrongEdition(it.title, expectedTitles) }
            if (validMangas.isEmpty()) continue

            val directHit = validMangas
                .mapNotNull { candidate ->
                    val score = titleMatchScore(candidate.title, expectedTitles)
                    if (score > 0.0) candidate to score else null
                }
                .maxByOrNull { it.second }
                ?.first

            val queryNorm = normalizeTitle(query)
            val isAltQuery = queryNorm in altNormSet
            val fallbackHit = if (directHit == null && isAltQuery && queryNorm.length >= 6) {
                val queryMeaningful = extractMeaningfulStems(queryNorm)
                if (queryMeaningful.isNotEmpty()) {
                    validMangas.take(5).firstOrNull { cand ->
                        val candMeaningful = extractMeaningfulStems(normalizeTitle(cand.title))
                        val common = candMeaningful.intersect(queryMeaningful).size
                        val maxSz = maxOf(candMeaningful.size, queryMeaningful.size).coerceAtLeast(1)
                        val ratio = common.toDouble() / maxSz.toDouble()
                        (queryMeaningful.size >= 2 && common >= 2 && ratio >= 0.50) ||
                            (queryMeaningful.size == 1 && candMeaningful.size == 1 && common == 1)
                    }
                } else {
                    null
                }
            } else {
                null
            }

            val found = directHit ?: fallbackHit
            if (found != null) {
                matchedSManga = found
                matchedQuery = query
                break
            }
        }
        if (!anyQuerySucceeded && lastError != null) {
            throw lastError
        }

        val targetManga = matchedSManga ?: return null
        val chapters = retryOnceOnIoError {
            source.getMangaUpdate(
                manga = targetManga,
                chapters = emptyList(),
                fetchDetails = false,
                fetchChapters = true,
            ).chapters
        }
        if (chapters.isEmpty()) return null

        val titleForParse = targetManga.title.ifBlank { matchedQuery }
        val parsedPairs = chapters.map { ch ->
            val rawNum = ch.chapter_number.toDouble()
            val num = if (rawNum > 0.0) {
                rawNum
            } else {
                ChapterRecognition.parseChapterNumber(
                    mangaTitle = titleForParse,
                    chapterName = ch.name,
                    chapterNumber = null,
                )
            }
            ch.name to num
        }

        val maxParsed = parsedPairs
            .map { it.second }
            .filter { num ->
                num > 0.0 &&
                    num < 10_000.0 &&
                    !(num in 2018.0..2030.0 && max(currentMaxChapter, chapters.size.toDouble()) < 250.0)
            }
            .maxOrNull()

        val logicalCount = estimateLogicalChapterCount(parsedPairs)
        val resolvedMax = when {
            maxParsed == null -> logicalCount.takeIf { it > 0 }?.toDouble() ?: chapters.size.toDouble()
            logicalCount > maxParsed * 1.25 -> logicalCount.toDouble()
            else -> maxParsed
        }
        return resolvedMax.takeIf { it > 0.0 }?.let { maxCh -> Triple(maxCh, logicalCount.coerceAtLeast(chapters.size), targetManga) }
    }

    private fun estimateMaxChapter(manga: Manga, localChapters: List<Chapter>): Double {
        val parsedPairs = localChapters.map { ch ->
            val num = if (ch.chapterNumber > 0.0) {
                ch.chapterNumber
            } else {
                ChapterRecognition.parseChapterNumber(
                    mangaTitle = manga.title,
                    chapterName = ch.name,
                    chapterNumber = null,
                )
            }
            ch.name to num
        }

        val parsedMax = parsedPairs
            .map { it.second }
            .filter { it > 0.0 && it < 10_000.0 }
            .maxOrNull()

        val logicalCount = estimateLogicalChapterCount(parsedPairs)
        return when {
            parsedMax == null -> logicalCount.takeIf { it > 0 }?.toDouble() ?: localChapters.size.toDouble()
            logicalCount > parsedMax * 1.25 -> logicalCount.toDouble()
            else -> parsedMax
        }
    }

    private fun estimateLocalLogicalCount(manga: Manga, localChapters: List<Chapter>): Int {
        val parsedPairs = localChapters.map { ch ->
            val num = if (ch.chapterNumber > 0.0) {
                ch.chapterNumber
            } else {
                ChapterRecognition.parseChapterNumber(
                    mangaTitle = manga.title,
                    chapterName = ch.name,
                    chapterNumber = null,
                )
            }
            ch.name to num
        }
        return estimateLogicalChapterCount(parsedPairs).coerceAtLeast(localChapters.size)
    }

    private fun countMissingChapters(localChapters: List<Chapter>): Int {
        val nums = localChapters
            .asSequence()
            .filter { it.isRecognizedNumber && it.chapterNumber > 0.0 && it.chapterNumber < 10_000.0 }
            .map { floor(it.chapterNumber).toInt() }
            .distinct()
            .sorted()
            .toList()
        if (nums.size < 2) return 0
        var missing = 0
        for (i in 1 until nums.size) {
            val gap = nums[i] - nums[i - 1] - 1
            if (gap in 1..200) missing += gap
        }
        return missing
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

    private fun extractStems(normalized: String): Set<String> {
        val stopWords = setOf(
            "the", "and", "for", "with", "from", "that", "this",
            "или", "для", "под", "над", "при", "про", "без", "как", "что", "это",
        )
        return normalized
            .split(' ')
            .asSequence()
            .filter { it.length >= 3 && it !in stopWords }
            .map { word -> if (word.length >= 6) word.take(5) else word }
            .toSet()
    }

    private fun extractMeaningfulStems(normTitle: String): Set<String> {
        val stopWords = setOf(
            "что", "чтобы", "то", "не", "ни", "так", "со", "на", "по", "из", "от", "до",
            "за", "во", "об", "обо", "для", "как", "это", "эти", "этот", "эта", "все", "всё",
            "его", "ее", "её", "их", "мой", "моя", "мое", "моё", "мои", "мной", "мне", "меня",
            "твой", "твоя", "тебя", "тебе", "наш", "наша", "наше", "наши", "ваш", "ваша",
            "или", "но", "да", "нет", "без", "под", "над", "про", "при", "где", "кто", "чем",
            "был", "была", "было", "были", "быть", "стал", "стала", "стать", "раз", "еще", "ещё",
            "the", "and", "for", "with", "from", "that", "this", "not", "are", "was", "were",
            "you", "your", "our", "his", "her", "its", "into", "about", "what", "who", "how",
            "why", "when", "one", "all", "but", "out", "can", "will", "just", "than", "then",
            "tom", "vol", "part", "season", "chapter",
        )
        return normTitle.split(' ')
            .asSequence()
            .filter { it.length >= 3 && it !in stopWords }
            .map { w -> if (w.length > 6) w.substring(0, 6) else w }
            .toSet()
    }

    private fun titleMatchScore(candidateTitle: String, expectedTitles: List<String>): Double {
        val candNorm = normalizeTitle(candidateTitle)
        if (candNorm.length < 2) return 0.0
        val candCompact = candNorm.replace(" ", "")
        val candMeaningful = extractMeaningfulStems(candNorm)

        var best = 0.0
        for (expected in expectedTitles) {
            val expNorm = normalizeTitle(expected)
            if (expNorm.length < 2) continue
            val expCompact = expNorm.replace(" ", "")
            val expMeaningful = extractMeaningfulStems(expNorm)

            val minLen = minOf(candNorm.length, expNorm.length)
            val maxLen = maxOf(candNorm.length, expNorm.length)
            val lenRatio = minLen.toDouble() / maxLen.toDouble()

            val score = when {
                candNorm == expNorm -> 1.0
                candCompact.length >= 5 && candCompact == expCompact -> 0.98
                minLen >= 6 && lenRatio >= 0.58 && (candNorm.contains(expNorm) || expNorm.contains(candNorm)) -> 0.90
                else -> {
                    if (candMeaningful.isEmpty() || expMeaningful.isEmpty()) {
                        0.0
                    } else {
                        val common = candMeaningful.intersect(expMeaningful).size
                        val minSize = minOf(candMeaningful.size, expMeaningful.size)
                        val maxSize = maxOf(candMeaningful.size, expMeaningful.size)
                        val overlapMin = common.toDouble() / minSize.toDouble()
                        val overlapMax = common.toDouble() / maxSize.toDouble()
                        when {
                            minSize >= 2 && common >= 2 && overlapMin >= 0.65 && overlapMax >= 0.50 ->
                                0.55 + 0.35 * overlapMax
                            minSize == 1 && maxSize == 1 && common == 1 && minLen >= 4 ->
                                0.82
                            minSize == 1 && maxSize == 2 && common == 1 && (candMeaningful.intersect(expMeaningful).firstOrNull()?.length ?: 0) >= 5 && lenRatio >= 0.55 ->
                                0.62
                            else -> 0.0
                        }
                    }
                }
            }
            if (score > best) best = score
        }
        return best
    }

    private fun titlesMatch(candidateTitle: String, expectedTitles: List<String>): Boolean {
        return titleMatchScore(candidateTitle, expectedTitles) > 0.0
    }

    private fun extractAltTitlesFromDescription(description: String?): List<String> {
        return extractAltTitlesPublic(description)
    }

    private fun buildSearchQueries(
        ogTitle: String,
        localTitle: String,
        altTitles: List<String> = emptyList(),
    ): List<String> {
        val bracketRegex = Regex("\\([^)]*\\)|\\[[^\\]]*\\]|\\{[^}]*\\}")
        val spaceRegex = Regex("\\s+")
        val raw = listOf(localTitle, ogTitle)
            .map { it.trim() }
            .filter { it.length >= 2 }

        val expanded = buildList {
            for (title in raw) {
                val noYo = title.replace('ё', 'е').replace('Ё', 'Е')
                // Сначала вариант с "е" (почти все RU-поиски индексируют через "е"), потом оригинал с "ё"
                add(noYo)
                if (noYo != title) {
                    add(title)
                }
                val noBrackets = noYo
                    .replace(bracketRegex, " ")
                    .replace(spaceRegex, " ")
                    .trim()
                if (noBrackets.length >= 2) {
                    add(noBrackets)
                }
                val beforeSep = noBrackets
                    .split(" / ", " | ", " — ", " - ", ": ")
                    .firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (beforeSep.length >= 4) {
                    add(beforeSep)
                }
                val words = beforeSep.ifBlank { noBrackets }
                    .split(' ')
                    .filter { it.length >= 3 }
                if (words.size >= 4) {
                    add(words.takeLast(3).joinToString(" "))
                    add(words.take(3).joinToString(" "))
                }
            }
            val prioritizedAlts = altTitles.sortedBy { alt ->
                when {
                    alt.any { it in '\u0400'..'\u04FF' } -> 0
                    alt.any { it in 'a'..'z' || it in 'A'..'Z' } -> 1
                    else -> 2
                }
            }
            for (alt in prioritizedAlts.take(4)) {
                val cleanAlt = alt
                    .replace('ё', 'е')
                    .replace('Ё', 'Е')
                    .replace(bracketRegex, " ")
                    .replace(spaceRegex, " ")
                    .trim()
                if (cleanAlt.length >= 3) {
                    add(cleanAlt)
                }
            }
        }

        val seenExact = mutableSetOf<String>()
        fun dedup(list: List<String>): List<String> = list.filter { query ->
            val key = query.lowercase().replace(spaceRegex, " ").trim()
            normalizeTitle(query).length >= 2 && seenExact.add(key)
        }
        val altNormPool = altTitles.map { normalizeTitle(it) }.toSet()
        val (altCandidates, mainCandidates) = expanded.partition { q ->
            val n = normalizeTitle(q)
            n in altNormPool && raw.none { normalizeTitle(it) == n }
        }
        val pickedMain = dedup(mainCandidates).take(4)
        val pickedAlts = dedup(altCandidates).take(3)
        return (pickedMain + pickedAlts).take(7)
    }

    private fun normalizeTitle(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("""\p{Mn}+"""), "")
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
    }

    @Immutable
    data class RadarBatchState(
        val isRunning: Boolean = false,
        val processed: Int = 0,
        val total: Int = 0,
        val foundAhead: Int = 0,
    )


    suspend fun findRepairCandidate(
        manga: Manga,
        localChapters: List<Chapter>,
        trySameSourceFirst: Boolean,
    ): RadarRepairCandidate? = findRepairCandidates(
        manga = manga,
        localChapters = localChapters,
        trySameSourceFirst = trySameSourceFirst,
        maxCandidates = 1,
    ).firstOrNull()

    suspend fun findRepairCandidates(
        manga: Manga,
        localChapters: List<Chapter>,
        trySameSourceFirst: Boolean,
        maxCandidates: Int = 3,
    ): List<RadarRepairCandidate> = withIOContext {
        if (manga.isLocal() || manga.source == MERGED_SOURCE_ID) return@withIOContext emptyList()

        val currentMax = estimateMaxChapter(manga, localChapters)
        val customRadarQuery = TakimiMetadataStore.getRadarQuery(manga.id)
        val altTitles = buildList {
            if (customRadarQuery.isNotBlank()) add(customRadarQuery)
            addAll(extractAltTitlesFromDescription(manga.description))
        }.distinct()
        val baseSearchQueries = buildSearchQueries(manga.ogTitle, manga.title, altTitles)
        val searchQueries = if (customRadarQuery.isNotBlank()) {
            val noYo = customRadarQuery.replace('ё', 'е').replace('Ё', 'Е')
            (listOf(noYo, customRadarQuery) + baseSearchQueries).distinct().take(7)
        } else {
            baseSearchQueries
        }
        if (searchQueries.isEmpty()) return@withIOContext emptyList()

        val candidateTitles = buildList {
            addAll(searchQueries)
            addAll(altTitles)
            add(manga.title.trim())
            add(manga.ogTitle.trim())
        }.filter { it.isNotBlank() }.distinct()

        val found = mutableListOf<RadarRepairCandidate>()

        // Step 1: Try repairing broken URL on the SAME source first
        if (trySameSourceFirst) {
            val sameSource = sourceManager.get(manga.source) as? CatalogueSource
            if (sameSource != null) {
                val sameHit = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                    runCatching {
                        findRemoteMaxChapter(
                            source = sameSource,
                            searchQueries = searchQueries,
                            expectedTitles = candidateTitles,
                            currentMaxChapter = currentMax,
                            altTitles = altTitles,
                            excludeUrl = manga.url,
                        )
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                }
                if (sameHit != null && sameHit.third.url.isNotBlank() && sameHit.third.url != manga.url) {
                    val sameCandidate = RadarRepairCandidate(
                        sourceId = sameSource.id,
                        sourceName = sameSource.name,
                        remoteUrl = sameHit.third.url,
                        remoteTitle = sameHit.third.title.ifBlank { manga.title },
                        remoteThumbnailUrl = sameHit.third.thumbnail_url,
                        remoteMaxChapter = sameHit.first,
                        isSameSourceUrlFix = true,
                    )
                    if (maxCandidates <= 1) {
                        return@withIOContext listOf(sameCandidate)
                    }
                    found.add(sameCandidate)
                }
            }
        }

        // Step 2: Search replacement on other online sources
        val pinnedIds = sourcePreferences.pinnedSources().get()
            .mapNotNull { it.toLongOrNull() }
            .toSet()
        val disabledSources = sourcePreferences.disabledSources().get()
        val ignoredSources = ignoredSourcesPref.get()
        val currentLang = sourceManager.get(manga.source)?.lang?.lowercase()?.takeIf { it.isNotBlank() && it != "all" }
        val sameLangOnly = sameLangOnlyPref.get()
        val priorityTokens = getPrioritySourceTokens(preferenceStore)

        val candidates = sourceManager.getOnlineSources()
            .asSequence()
            .filter { src ->
                val langMatches = !sameLangOnly ||
                    currentLang == null ||
                    src.lang.lowercase() == currentLang ||
                    src.lang.lowercase() == "all"
                val srcIdStr = src.id.toString()
                src.id != manga.source &&
                    src.id != MERGED_SOURCE_ID &&
                    src !is MergedSource &&
                    langMatches &&
                    srcIdStr !in disabledSources &&
                    srcIdStr !in ignoredSources &&
                    !isSourceInCooldown(src.id)
            }
            .sortedWith(
                compareBy<CatalogueSource> { priorityRankForSourceName(it.name, priorityTokens) }
                    .thenBy { src -> if (src.id in pinnedIds) 0 else 1 }
                    .thenBy { src -> src.name.lowercase() },
            )
            .distinctBy { it.id }
            .take(maxSourcesPref.get().coerceIn(4, 18))
            .toList()

        for (batch in candidates.chunked(2)) {
            val batchHits = coroutineScope {
                batch.map { src ->
                    async {
                        val hit = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                            runCatching {
                                findRemoteMaxChapter(
                                    source = src,
                                    searchQueries = searchQueries,
                                    expectedTitles = candidateTitles,
                                    currentMaxChapter = currentMax,
                                    altTitles = altTitles,
                                )
                            }.onFailure {
                                if (it is CancellationException) throw it
                                recordSourceFailure(src.id, src.name, shortErrorLabel(it))
                            }.onSuccess {
                                recordSourceSuccess(src.id)
                            }.getOrNull()
                        }
                        src to hit
                    }
                }.awaitAll()
            }

            for ((src, hit) in batchHits) {
                if (hit == null) continue
                val (remoteMax, _, remoteSManga) = hit
                if (remoteSManga.url.isBlank()) continue
                val sane = currentMax <= 0.0 || remoteMax <= currentMax || isSaneChapterJump(currentMax, remoteMax, localChapters.size)
                if (!sane) continue

                found.add(
                    RadarRepairCandidate(
                        sourceId = src.id,
                        sourceName = src.name,
                        remoteUrl = remoteSManga.url,
                        remoteTitle = remoteSManga.title.ifBlank { manga.title },
                        remoteThumbnailUrl = remoteSManga.thumbnail_url,
                        remoteMaxChapter = remoteMax,
                        isSameSourceUrlFix = false,
                    ),
                )
            }

            val strongCount = found.count { currentMax <= 0.0 || it.remoteMaxChapter >= currentMax }
            if (strongCount >= maxCandidates) {
                val allNonPriority = priorityTokens.isNotEmpty() &&
                    batch.all { priorityRankForSourceName(it.name, priorityTokens) == Int.MAX_VALUE }
                if (allNonPriority) break
            }
        }

        found
            .distinctBy { it.sourceId to it.remoteUrl }
            .sortedWith(
                compareByDescending<RadarRepairCandidate> { it.isSameSourceUrlFix }
                    .thenByDescending { it.remoteMaxChapter },
            )
            .take(maxCandidates.coerceAtLeast(1))
    }

    companion object {
        const val CACHE_PREF_KEY = "takimisu_source_radar_cache_v4"
        const val AUTO_SCAN_PREF_KEY = "takimisu_source_radar_auto_scan_v1"
        const val MAX_SOURCES_PREF_KEY = "takimisu_source_radar_max_sources_v1"
        const val SHOW_BADGE_PREF_KEY = "takimisu_source_radar_show_badge_v1"
        const val SAME_LANG_ONLY_PREF_KEY = "takimisu_source_radar_same_lang_v1"
        const val AUTO_AFTER_UPDATE_PREF_KEY = "takimisu_source_radar_auto_after_update_v1"
        const val IGNORED_MANGA_PREF_KEY = "takimisu_source_radar_ignored_manga_v1"
        const val IGNORED_SOURCES_PREF_KEY = "takimisu_source_radar_ignored_sources_v1"
        const val SMART_SHELVES_BACKUP_KEY = "takimisu_smart_shelves_json_v1"
        const val NOTIFY_BATCH_PREF_KEY = "takimisu_source_radar_notify_batch_v1"
        const val PRIORITY_SOURCES_PREF_KEY = "takimisu_source_radar_priority_sources_v1"

        private val cacheIoLock = Any()
        private val brokenErrorsByManga = ConcurrentHashMap<Long, String>()

        fun markBrokenError(mangaId: Long, message: String) {
            if (mangaId > 0L && message.isNotBlank()) {
                brokenErrorsByManga[mangaId] = message
            }
        }

        fun clearBrokenError(mangaId: Long) {
            brokenErrorsByManga.remove(mangaId)
        }

        fun classifyErrorMessage(rawMessage: String): RadarErrorCategory {
            val msg = rawMessage.lowercase()
            return when {
                Regex("""\b(?:401|403|429|5[0-9]{2})\b""").containsMatchIn(msg) ||
                    "cloudflare" in msg || "captcha" in msg ||
                    "too many requests" in msg || "rate limit" in msg ||
                    "timeout" in msg || "timed out" in msg || "таймаут" in msg ||
                    "unable to resolve host" in msg || "failed to connect" in msg ||
                    "connection reset" in msg || "connection refused" in msg ||
                    "предохранителем" in msg || "авториз" in msg ||
                    "login" in msg || "webview" in msg -> RadarErrorCategory.TEMPORARY_OR_AUTH
                Regex("""\b(?:404|410)\b""").containsMatchIn(msg) ||
                    "url серии изменился" in msg ||
                    "старого api" in msg ||
                    "перенесите/мигрируйте" in msg ||
                    "manga not found" in msg ||
                    "series not found" in msg || "title not found" in msg -> RadarErrorCategory.URL_OR_404
                "источник не найден" in msg ||
                    "source not found" in msg ||
                    "451" in msg ||
                    "нет глав" in msg ||
                    "no chapters" in msg -> RadarErrorCategory.DEAD_OR_MISSING_SOURCE
                else -> RadarErrorCategory.TEMPORARY_OR_AUTH
            }
        }

        suspend fun detectUpdateErrorForManga(mangaId: Long): String? {
            brokenErrorsByManga[mangaId]?.let { return it }
            return runCatching {
                val errors = Injekt.get<GetLibraryUpdateErrorWithRelations>().subscribeAll().first()
                val err = errors.firstOrNull { it.mangaId == mangaId } ?: return@runCatching null
                val msgs = Injekt.get<GetLibraryUpdateErrorMessages>().await()
                msgs.firstOrNull { it.id == err.messageId }?.message
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        }

        private val ALT_TITLE_STOP_WORDS = setOf(
            "описание", "нет описания", "описание отсутствует", "синопсис", "сюжет",
            "манга", "манхва", "маньхуа", "вебтун", "комикс", "ранобэ", "новелла",
            "от переводчика", "примечание", "перевод", "онгоинг", "завершено", "завершен",
            "продолжается", "приостановлено", "заморожено", "неизвестно", "отсутствует",
            "description", "synopsis", "summary", "ongoing", "completed", "hiatus",
            "manhwa", "manhua", "manga", "webtoon", "comic", "novel", "unknown", "none", "n/a",
        )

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

        fun extractAltTitlesPublic(description: String?): List<String> {
            if (description.isNullOrBlank()) return emptyList()
            val lines = description.lines().map { it.trim() }
            val headerRegex = Regex(
                """^(?:альтернативн\p{L}*\s+названи\p{L}*|други\p{L}*\s+названи\p{L}*|синоним\p{L}*|alternative\s+titles?|alt\.?\s+titles?|also\s+known\s+as|associated\s+names?|other\s+names?)\s*[:：\-]?\s*(.*)$""",
                RegexOption.IGNORE_CASE,
            )
            val metaLineRegex = Regex(
                """^(?:original|translated|publication|updated|status|statistics|score|rating|votes|follows|reviews|comments|chapters|description|external\s+links?|uploaders?|author|artist|genres?|tags?|year|type|serialization|publisher|source|статус|автор|художник|жанры?|теги|год|перевод|издатель|описание|ссылки|глав)\s*[:：]""",
                RegexOption.IGNORE_CASE,
            )
            val bulletStartRegex = Regex("""^[•·\-–—*◦▪‣]\s*""")
            val rawChunks = mutableListOf<String>()

            val firstIdx = lines.indexOfFirst { it.isNotBlank() }
            if (firstIdx >= 0) {
                val firstLine = lines[firstIdx]
                val secondLine = lines.drop(firstIdx + 1).firstOrNull { it.isNotBlank() }.orEmpty()
                val looksLikeMetaNext = secondLine.startsWith("★") ||
                    secondLine.startsWith("☆") ||
                    secondLine.lowercase().startsWith("альтернатив") ||
                    secondLine.lowercase().startsWith("другие назван") ||
                    secondLine.lowercase().contains("голосов")
                val looksLikeTitleLine = firstLine.length in 3..78 &&
                    '★' !in firstLine &&
                    '☆' !in firstLine &&
                    '.' !in firstLine &&
                    '!' !in firstLine &&
                    '?' !in firstLine &&
                    "http" !in firstLine.lowercase() &&
                    firstLine.count { it == ',' } <= 1 &&
                    !metaLineRegex.containsMatchIn(firstLine) &&
                    looksLikeMetaNext
                if (looksLikeTitleLine && headerRegex.matchEntire(firstLine) == null) {
                    rawChunks.add(firstLine)
                }
            }

            var i = 0
            while (i < lines.size) {
                val m = headerRegex.matchEntire(lines[i])
                if (m != null) {
                    val inlineRest = m.groupValues.getOrNull(1).orEmpty().trim()
                    if (inlineRest.isNotEmpty()) {
                        rawChunks.add(inlineRest)
                    } else {
                        var j = i + 1
                        // Skip up to 1 blank line right after "Alternative Titles:" (XCOMIC/Comick format)
                        if (j < lines.size && lines[j].isBlank()) {
                            j++
                        }
                        val blockStart = j
                        var collected = 0
                        while (j < lines.size && j < blockStart + 40) {
                            val nextLine = lines[j]
                            if (nextLine.isBlank()) {
                                if (collected > 0) break
                                j++
                                continue
                            }
                            if (metaLineRegex.containsMatchIn(nextLine)) break
                            val isBullet = bulletStartRegex.containsMatchIn(nextLine) || nextLine.endsWith("•")
                            if (!isBullet && collected >= 4) break
                            if (!isBullet && nextLine.length > 140 && '/' !in nextLine && '|' !in nextLine && ';' !in nextLine) break
                            rawChunks.add(nextLine)
                            collected++
                            j++
                        }
                        i = j - 1
                    }
                }
                i++
            }

            return rawChunks
                .flatMap { it.split('/', '|', ';', '•') }
                .map { part ->
                    part.trim()
                        .replace(bulletStartRegex, "")
                        .trim('"', '\'', '«', '»', '-', '–', '—', '*', '·', '•')
                        .replace(Regex("""\s+"""), " ")
                        .trim()
                }
                .filter { part ->
                    val low = part.lowercase()
                    part.length in 3..85 &&
                        !metaLineRegex.containsMatchIn(part) &&
                        "http" !in low &&
                        low !in ALT_TITLE_STOP_WORDS
                }
                .distinct()
        }

        fun extractFallbackQueriesForManga(manga: Manga): List<String> {
            val custom = TakimiMetadataStore.getRadarQuery(manga.id)
            val alts = extractAltTitlesPublic(manga.description)
            val mainLow = manga.title.trim().lowercase()
            return buildList {
                if (custom.isNotBlank()) add(custom.trim())
                if (manga.ogTitle.isNotBlank() && manga.ogTitle.trim().lowercase() != mainLow) {
                    add(manga.ogTitle.trim())
                }
                addAll(
                    alts.sortedBy { alt ->
                        when {
                            alt.any { it in '\u0400'..'\u04FF' } -> 0
                            alt.any { it in 'a'..'z' || it in 'A'..'Z' } -> 1
                            else -> 2
                        }
                    },
                )
            }
                .map { it.replace('ё', 'е').replace('Ё', 'Е').trim() }
                .filter { it.length >= 3 && it.lowercase() != mainLow }
                .distinct()
                .take(3)
        }

        fun getPrioritySourceTokens(preferenceStore: PreferenceStore = Injekt.get()): List<String> {
            return preferenceStore.getString(PRIORITY_SOURCES_PREF_KEY, "").get()
                .split(',', ';', '\n')
                .map { it.trim().lowercase() }
                .filter { it.length >= 2 }
        }

        fun priorityRankForSourceName(sourceName: String, tokens: List<String>): Int {
            if (tokens.isEmpty()) return Int.MAX_VALUE
            val low = sourceName.lowercase()
            val idx = tokens.indexOfFirst { token -> low.contains(token) }
            return if (idx >= 0) idx else Int.MAX_VALUE
        }

        fun sortAlternativesByPriority(
            alternatives: List<RadarAlternative>,
            preferenceStore: PreferenceStore = Injekt.get(),
        ): List<RadarAlternative> {
            val tokens = getPrioritySourceTokens(preferenceStore)
            if (tokens.isEmpty() || alternatives.size <= 1) return alternatives
            return alternatives.sortedWith(
                compareByDescending<RadarAlternative> { alt ->
                    val isPrio = priorityRankForSourceName(alt.sourceName, tokens) != Int.MAX_VALUE
                    alt.aheadBy + if (isPrio) 1 else 0
                }
                    .thenBy { priorityRankForSourceName(it.sourceName, tokens) }
                    .thenByDescending { it.aheadBy },
            )
        }

        const val BATCH_CATEGORY_IDS_PREF_KEY = "takimisu_radar_batch_category_ids_v1"
        private const val CACHE_FILE_NAME = "takimisu_radar_cache.json"

        private val cacheFileLock = Any()

        @Volatile
        private var cacheFile: File? = null

        private val _cacheRevision = MutableStateFlow(0)
        val cacheRevision: StateFlow<Int> = _cacheRevision.asStateFlow()

        fun initCacheDir(context: Context, preferenceStore: PreferenceStore = Injekt.get()) {
            synchronized(cacheFileLock) {
                if (cacheFile == null) {
                    cacheFile = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
                }
                val file = cacheFile!!
                if (!file.exists()) {
                    val legacyRaw = preferenceStore.getString(CACHE_PREF_KEY, "").get()
                    if (legacyRaw.length > 2) {
                        runCatching {
                            file.writeText(legacyRaw, Charsets.UTF_8)
                            preferenceStore.getString(CACHE_PREF_KEY, "{}").set("{}")
                        }
                    }
                }
            }
        }

        private fun readCacheEntries(preferenceStore: PreferenceStore): Map<String, RadarCacheEntry> {
            synchronized(cacheFileLock) {
                val file = cacheFile
                val raw = if (file != null && file.exists()) {
                    runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                } else {
                    preferenceStore.getString(CACHE_PREF_KEY, "{}").get()
                }
                if (raw.isBlank() || raw == "{}") return emptyMap()
                return runCatching {
                    cacheJson.decodeFromString<Map<String, RadarCacheEntry>>(raw)
                }.getOrDefault(emptyMap())
            }
        }

        private fun writeCacheEntries(
            entries: Map<String, RadarCacheEntry>,
            preferenceStore: PreferenceStore,
        ) {
            synchronized(cacheFileLock) {
                val payload = runCatching { cacheJson.encodeToString(entries) }.getOrNull() ?: return
                val file = cacheFile
                if (file != null) {
                    runCatching {
                        val tmp = File(file.parentFile, "$CACHE_FILE_NAME.tmp")
                        tmp.writeText(payload, Charsets.UTF_8)
                        if (!tmp.renameTo(file)) {
                            file.writeText(payload, Charsets.UTF_8)
                            tmp.delete()
                        }
                    }
                } else {
                    runCatching { preferenceStore.getString(CACHE_PREF_KEY, "{}").set(payload) }
                }
                _cacheRevision.value = _cacheRevision.value + 1
            }
        }

        fun getCacheStats(preferenceStore: PreferenceStore = Injekt.get()): Pair<Int, Int> {
            val parsed = readCacheEntries(preferenceStore)
            val total = parsed.size
            val ahead = parsed.values.count { (it.match?.aheadBy ?: 0) >= 1 }
            return total to ahead
        }

        fun clearCacheForManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()) {
            synchronized(cacheIoLock) {
                val parsed = readCacheEntries(preferenceStore)
                val key = mangaId.toString()
                if (key in parsed) {
                    val updated = parsed - key
                    writeCacheEntries(updated, preferenceStore)
                    refreshAheadMapFromEntries(updated)
                } else {
                    _aheadMap.value = _aheadMap.value - mangaId
                    _matchMap.value = _matchMap.value - mangaId
                }
            }
        }
        private const val RADAR_BATCH_NOTIFICATION_ID = -9901

        private const val SOURCE_COOLDOWN_MILLIS = 15L * 60L * 1000L
        private const val SOURCE_FAILURE_THRESHOLD = 2
        private val sourceFailCounts = ConcurrentHashMap<Long, Int>()
        private val sourceCooldownUntil = ConcurrentHashMap<Long, Long>()

        private fun isSourceInCooldown(sourceId: Long): Boolean {
            if (RadarSourceHealth.shouldSkipInBatch(sourceId)) return true
            val until = sourceCooldownUntil[sourceId] ?: return false
            if (System.currentTimeMillis() >= until) {
                sourceCooldownUntil.remove(sourceId)
                sourceFailCounts.remove(sourceId)
                return false
            }
            return true
        }

        private fun recordSourceFailure(sourceId: Long, sourceName: String = "", reason: String = "") {
            val count = (sourceFailCounts[sourceId] ?: 0) + 1
            sourceFailCounts[sourceId] = count
            if (count >= SOURCE_FAILURE_THRESHOLD) {
                sourceCooldownUntil[sourceId] = System.currentTimeMillis() + SOURCE_COOLDOWN_MILLIS
            }
            if (reason != "404") {
                val code = when {
                    "429" in reason -> 429
                    "403" in reason || "CF" in reason -> 403
                    "5xx" in reason -> 503
                    else -> null
                }
                RadarSourceHealth.recordFailure(
                    sourceId = sourceId,
                    sourceName = sourceName,
                    error = if (reason.isNotBlank()) RuntimeException(reason) else null,
                    httpCode = code,
                )
            }
        }

        private fun recordSourceSuccess(sourceId: Long) {
            sourceFailCounts.remove(sourceId)
            sourceCooldownUntil.remove(sourceId)
            RadarSourceHealth.recordSuccess(sourceId)
        }

        fun clearMemoryCooldowns() {
            sourceFailCounts.clear()
            sourceCooldownUntil.clear()
        }

        private val batchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val _batchState = MutableStateFlow(RadarBatchState())
        val batchState: StateFlow<RadarBatchState> = _batchState.asStateFlow()

        private val _aheadMap = MutableStateFlow<Map<Long, Int>>(emptyMap())
        val aheadMap: StateFlow<Map<Long, Int>> = _aheadMap.asStateFlow()

        private val _matchMap = MutableStateFlow<Map<Long, RadarMatch>>(emptyMap())
        val matchMap: StateFlow<Map<Long, RadarMatch>> = _matchMap.asStateFlow()

        private val _lastStatusMap = MutableStateFlow<Map<Long, String>>(emptyMap())
        val lastStatusMap: StateFlow<Map<Long, String>> = _lastStatusMap.asStateFlow()

        fun setStatus(mangaId: Long, message: String?) {
            _lastStatusMap.value = if (message.isNullOrBlank()) {
                _lastStatusMap.value - mangaId
            } else {
                _lastStatusMap.value + (mangaId to message)
            }
        }

        @Volatile
        private var aheadMapLoaded = false
        private var batchJob: Job? = null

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

        fun getCacheStats(rawJson: String): Pair<Int, Int> {
            if (rawJson.isBlank()) return 0 to 0
            val parsed: Map<String, RadarCacheEntry> = try {
                cacheJson.decodeFromString(rawJson)
            } catch (_: Exception) {
                return 0 to 0
            }
            val total = parsed.size
            val ahead = parsed.values.count { (it.match?.aheadBy ?: 0) >= 1 }
            return total to ahead
        }

        fun ensureAheadMapLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
            if (aheadMapLoaded) return
            synchronized(cacheIoLock) {
                if (aheadMapLoaded) return
                val parsed = readCacheEntries(preferenceStore)
                refreshAheadMapFromEntries(parsed)
                aheadMapLoaded = true
            }
        }

        private fun refreshAheadMapFromEntries(
            entries: Map<String, RadarCacheEntry>,
            maxAgeMillis: Long = RADAR_CACHE_TTL_MILLIS,
        ) {
            val now = System.currentTimeMillis()
            val freshMatches = entries.values
                .asSequence()
                .filter { entry -> (now - entry.checkedAtMillis) <= maxAgeMillis }
                .mapNotNull { it.match }
                .toList()
            _aheadMap.value = freshMatches
                .filter { it.aheadBy >= 1 }
                .associate { it.mangaId to it.aheadBy }
            _matchMap.value = freshMatches.associateBy { it.mangaId }
        }

        fun clearCache(preferenceStore: PreferenceStore = Injekt.get()) {
            synchronized(cacheIoLock) {
                writeCacheEntries(emptyMap(), preferenceStore)
                preferenceStore.getString(CACHE_PREF_KEY, "{}").set("{}")
                _aheadMap.value = emptyMap()
                _matchMap.value = emptyMap()
            }
        }

        fun ignoreManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()) {
            val pref = preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet())
            val next: Set<String> = pref.get() + mangaId.toString()
            pref.set(next)

            synchronized(cacheIoLock) {
                val parsed = readCacheEntries(preferenceStore)
                if (parsed.containsKey(mangaId.toString())) {
                    val updated = parsed - mangaId.toString()
                    writeCacheEntries(updated, preferenceStore)
                    refreshAheadMapFromEntries(updated)
                } else {
                    _aheadMap.value = _aheadMap.value - mangaId
                    _matchMap.value = _matchMap.value - mangaId
                }
            }
        }

        fun unignoreManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()) {
            val pref = preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet())
            val current = pref.get()
            if (mangaId.toString() in current) {
                pref.set(current - mangaId.toString())
            }
        }

        fun clearIgnored(preferenceStore: PreferenceStore = Injekt.get()) {
            preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet()).set(emptySet())
        }

        fun ignoreSource(sourceId: Long, preferenceStore: PreferenceStore = Injekt.get()) {
            val pref = preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet())
            pref.set(pref.get() + sourceId.toString())

            synchronized(cacheIoLock) {
                val parsed = readCacheEntries(preferenceStore)
                var changed = false
                val updated = parsed.toMutableMap()
                for ((key, entry) in parsed) {
                    val m = entry.match ?: continue
                    val remainingAlts = m.alternatives.filterNot { it.sourceId == sourceId }
                    if (m.sourceId == sourceId) {
                        changed = true
                        val nextAlt = remainingAlts.firstOrNull()
                        if (nextAlt != null) {
                            updated[key] = entry.copy(
                                match = m.copy(
                                    sourceId = nextAlt.sourceId,
                                    sourceName = nextAlt.sourceName,
                                    remoteMaxChapter = nextAlt.remoteMaxChapter,
                                    aheadBy = nextAlt.aheadBy,
                                    remoteUrl = nextAlt.remoteUrl,
                                    remoteTitle = nextAlt.remoteTitle,
                                    remoteThumbnailUrl = nextAlt.remoteThumbnailUrl,
                                    alternatives = remainingAlts,
                                ),
                            )
                        } else {
                            updated.remove(key)
                        }
                    } else if (remainingAlts.size != m.alternatives.size) {
                        changed = true
                        updated[key] = entry.copy(match = m.copy(alternatives = remainingAlts))
                    }
                }
                if (changed) {
                    writeCacheEntries(updated, preferenceStore)
                    refreshAheadMapFromEntries(updated)
                }
            }
        }

        fun clearIgnoredSources(preferenceStore: PreferenceStore = Injekt.get()) {
            preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet()).set(emptySet())
        }

        fun exportTakimiSuConfig(preferenceStore: PreferenceStore = Injekt.get()): String {
            val backup = TakimiSuConfigBackup(
                smartShelvesJson = preferenceStore.getString(TakimiBackupManager.SMART_SHELVES_JSON_PREF_KEY, "").get()
                    .ifBlank { preferenceStore.getString(SMART_SHELVES_BACKUP_KEY, "").get() },
                autoScan = preferenceStore.getBoolean(AUTO_SCAN_PREF_KEY, true).get(),
                maxSources = preferenceStore.getInt(MAX_SOURCES_PREF_KEY, RADAR_MAX_SOURCES).get(),
                sameLangOnly = preferenceStore.getBoolean(SAME_LANG_ONLY_PREF_KEY, true).get(),
                autoAfterUpdate = preferenceStore.getBoolean(AUTO_AFTER_UPDATE_PREF_KEY, false).get(),
                notifyBatch = preferenceStore.getBoolean(NOTIFY_BATCH_PREF_KEY, true).get(),
                showBadge = preferenceStore.getBoolean(SHOW_BADGE_PREF_KEY, true).get(),
                ignoredMangaIds = preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet()).get(),
                mangaNotes = MangaNotesStore.exportMap(preferenceStore),
                pinnedMangaIds = TakimiMetadataStore.exportPinned(preferenceStore),
                mangaRatings = TakimiMetadataStore.exportRatings(preferenceStore),
                customRadarQueries = TakimiMetadataStore.exportRadarQueries(preferenceStore),
                priorityRadarSources = preferenceStore.getString(PRIORITY_SOURCES_PREF_KEY, "").get(),
                scanPresets = eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.exportPresets(preferenceStore),
                mangaAutoScrollSpeeds = eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.exportSpeeds(preferenceStore),
                ignoredSourceIds = preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet()).get(),
            )
            return cacheJson.encodeToString(backup)
        }

        fun importTakimiSuConfig(
            rawJson: String,
            preferenceStore: PreferenceStore = Injekt.get(),
        ): Boolean {
            val backup: TakimiSuConfigBackup = try {
                cacheJson.decodeFromString(rawJson)
            } catch (_: Exception) {
                return false
            }
            if (backup.smartShelvesJson.isNotBlank()) {
                preferenceStore.getString(TakimiBackupManager.SMART_SHELVES_JSON_PREF_KEY, "").set(backup.smartShelvesJson)
            }
            preferenceStore.getBoolean(AUTO_SCAN_PREF_KEY, true).set(backup.autoScan)
            preferenceStore.getInt(MAX_SOURCES_PREF_KEY, RADAR_MAX_SOURCES).set(backup.maxSources)
            preferenceStore.getBoolean(SAME_LANG_ONLY_PREF_KEY, true).set(backup.sameLangOnly)
            preferenceStore.getBoolean(AUTO_AFTER_UPDATE_PREF_KEY, false).set(backup.autoAfterUpdate)
            preferenceStore.getBoolean(NOTIFY_BATCH_PREF_KEY, true).set(backup.notifyBatch)
            preferenceStore.getBoolean(SHOW_BADGE_PREF_KEY, true).set(backup.showBadge)
            preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet()).set(backup.ignoredMangaIds)
            if (backup.mangaNotes.isNotEmpty()) {
                MangaNotesStore.importMap(backup.mangaNotes, preferenceStore)
            }
            if (backup.pinnedMangaIds.isNotEmpty()) {
                TakimiMetadataStore.importPinned(backup.pinnedMangaIds, preferenceStore)
            }
            if (backup.mangaRatings.isNotEmpty()) {
                TakimiMetadataStore.importRatings(backup.mangaRatings, preferenceStore)
            }
            if (backup.customRadarQueries.isNotEmpty()) {
                TakimiMetadataStore.importRadarQueries(backup.customRadarQueries, preferenceStore)
            }
            if (backup.priorityRadarSources.isNotBlank()) {
                preferenceStore.getString(PRIORITY_SOURCES_PREF_KEY, "").set(backup.priorityRadarSources)
            }
            if (backup.scanPresets.isNotEmpty()) {
                eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.importPresets(backup.scanPresets, preferenceStore)
            }
            if (backup.mangaAutoScrollSpeeds.isNotEmpty()) {
                eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.importSpeeds(backup.mangaAutoScrollSpeeds, preferenceStore)
            }
            preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet()).set(backup.ignoredSourceIds)
            return true
        }

        fun startBatchScanForMangaIds(mangaIds: List<Long>) {
            if (mangaIds.isEmpty() || batchJob?.isActive == true) return
            val idSet = mangaIds.toSet()
            batchJob = batchScope.launch {
                val preferenceStore: PreferenceStore = Injekt.get()
                val sourcePreferences: SourcePreferences = Injekt.get()
                val sourceManager: SourceManager = Injekt.get()
                val getLibraryManga: GetLibraryManga = Injekt.get()
                val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get()

                val radar = SourceRadar(
                    preferenceStore = preferenceStore,
                    sourcePreferences = sourcePreferences,
                    sourceManager = sourceManager,
                )

                val candidates = runCatching { getLibraryManga.await() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                    .distinctBy { it.manga.id }
                    .filter { it.manga.id in idSet }

                _batchState.value = RadarBatchState(
                    isRunning = true,
                    processed = 0,
                    total = candidates.size,
                    foundAhead = 0,
                )

                var foundCount = 0
                val foundLines = mutableListOf<String>()
                try {
                    for ((index, libManga) in candidates.withIndex()) {
                        val chapters = runCatching {
                            getChaptersByMangaId.await(libManga.manga.id)
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

                        val match = runCatching {
                            if (chapters == null) return@runCatching null
                            radar.scanIfNeeded(
                                manga = libManga.manga,
                                localChapters = chapters,
                                force = true,
                            )
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

                        if (match != null) {
                            foundCount++
                            val detail = if (match.aheadBy > 0) {
                                "+${match.aheadBy} на ${match.sourceName}"
                            } else {
                                "замена: ${match.sourceName}"
                            }
                            foundLines.add("${libManga.manga.title} ($detail)")
                        }

                        _batchState.value = RadarBatchState(
                            isRunning = true,
                            processed = index + 1,
                            total = candidates.size,
                            foundAhead = foundCount,
                        )
                    }
                    if (foundLines.isNotEmpty() &&
                        preferenceStore.getBoolean(NOTIFY_BATCH_PREF_KEY, true).get()
                    ) {
                        showBatchNotification(foundLines)
                    }
                } finally {
                    _batchState.value = _batchState.value.copy(isRunning = false)
                }
            }
        }

        private fun showBatchNotification(foundLines: List<String>) {
            if (foundLines.isEmpty()) return
            runCatching {
                val app = Injekt.get<Application>()
                val manager = NotificationManagerCompat.from(app)
                if (!manager.areNotificationsEnabled()) return@runCatching
                val launchIntent = app.packageManager.getLaunchIntentForPackage(app.packageName)
                val pendingIntent = launchIntent?.let { intent ->
                    PendingIntent.getActivity(
                        app,
                        RADAR_BATCH_NOTIFICATION_ID,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }
                val preview = foundLines.take(6).joinToString("\n")
                val suffix = if (foundLines.size > 6) "\n…и ещё ${foundLines.size - 6}" else ""
                val notification = app.notificationBuilder(Notifications.CHANNEL_NEW_CHAPTERS) {
                    setSmallIcon(app.applicationInfo.icon)
                    setContentTitle("Радар: найдено опережений — ${foundLines.size}")
                    setContentText(foundLines.first())
                    setStyle(NotificationCompat.BigTextStyle().bigText(preview + suffix))
                    setAutoCancel(true)
                    if (pendingIntent != null) {
                        setContentIntent(pendingIntent)
                    }
                }.build()
                manager.notify(RADAR_BATCH_NOTIFICATION_ID, notification)
            }
        }

        fun stopBatchScan() {
            batchJob?.cancel()
            batchJob = null
            _batchState.value = _batchState.value.copy(isRunning = false)
        }

        fun startBatchScan(): Boolean {
            if (batchJob?.isActive == true) return false
            batchJob = batchScope.launch {
                val preferenceStore: PreferenceStore = Injekt.get()
                val sourcePreferences: SourcePreferences = Injekt.get()
                val sourceManager: SourceManager = Injekt.get()
                val getLibraryManga: GetLibraryManga = Injekt.get()
                val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get()

                val radar = SourceRadar(
                    preferenceStore = preferenceStore,
                    sourcePreferences = sourcePreferences,
                    sourceManager = sourceManager,
                )

                val allowedCatIds = preferenceStore.getStringSet(BATCH_CATEGORY_IDS_PREF_KEY, emptySet()).get()
                    .mapNotNull { it.toLongOrNull() }
                    .toSet()

                val candidates = runCatching { getLibraryManga.await() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
                    .distinctBy { it.manga.id }
                    .filter { libManga ->
                        val inAllowedCategory = allowedCatIds.isEmpty() ||
                            libManga.categories.any { it in allowedCatIds } ||
                            (0L in allowedCatIds && libManga.categories.isEmpty())
                        inAllowedCategory &&
                            libManga.unreadCount <= 1L &&
                            libManga.manga.source != 0L &&
                            libManga.manga.source != MERGED_SOURCE_ID &&
                            !radar.isMangaIgnored(libManga.manga.id) &&
                            !radar.hasFreshCache(libManga.manga.id)
                    }

                _batchState.value = RadarBatchState(
                    isRunning = true,
                    processed = 0,
                    total = candidates.size,
                    foundAhead = 0,
                )

                var foundCount = 0
                val foundLines = mutableListOf<String>()
                try {
                    for ((index, libManga) in candidates.withIndex()) {
                        if (index > 0) {
                            delay(1_200L)
                        }
                        val chapters = runCatching {
                            getChaptersByMangaId.await(libManga.manga.id)
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

                        val match = runCatching {
                            if (chapters == null) return@runCatching null
                            radar.scanIfNeeded(
                                manga = libManga.manga,
                                localChapters = chapters,
                                force = false,
                            )
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

                        if (match != null) {
                            foundCount++
                            val detail = if (match.aheadBy > 0) {
                                "+${match.aheadBy} на ${match.sourceName}"
                            } else {
                                "замена: ${match.sourceName}"
                            }
                            foundLines.add("${libManga.manga.title} ($detail)")
                        }
                        _batchState.value = RadarBatchState(
                            isRunning = true,
                            processed = index + 1,
                            total = candidates.size,
                            foundAhead = foundCount,
                        )
                    }
                    if (foundLines.isNotEmpty() &&
                        preferenceStore.getBoolean(NOTIFY_BATCH_PREF_KEY, true).get()
                    ) {
                        showBatchNotification(foundLines)
                    }
                } finally {
                    _batchState.value = _batchState.value.copy(isRunning = false)
                }
            }
            return true
        }
    }
}
