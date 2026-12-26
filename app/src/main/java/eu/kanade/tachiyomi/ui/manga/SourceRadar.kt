package eu.kanade.tachiyomi.ui.manga

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.InFlightRequests
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.util.storage.VerifiedPayloadWriter
import eu.kanade.tachiyomi.util.system.notificationBuilder
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.TakimiTitleEngine
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterIdentity
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.chapter.service.missingChapterRanges
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.declaredAliases
import tachiyomi.domain.manga.model.workTitles
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.kmk.KMR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

private const val RADAR_CACHE_TTL_MILLIS = 36L * 60L * 60L * 1000L
private const val RADAR_MAX_SOURCES = 12
// KMK --> The budget covers search, confirmation and pagination. A socket still has its own 30 s timeout.
private const val RADAR_PER_SOURCE_TIMEOUT_MILLIS = 60_000L
// KMK <--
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
    val coveredMissingChapters: List<Int> = emptyList(),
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
    val coveredMissingChapters: List<Int> = emptyList(),
) {
    // KMK -->
    val continuationEnd: Double get() = if (aheadBy > 0) currentMaxChapter + aheadBy else remoteMaxChapter
    // KMK <--
}

@Serializable
private data class RememberedRadarDonor(
    val primarySource: Long,
    val primaryUrl: String,
    val sourceId: Long,
    val url: String,
    val title: String,
    val checkedAtMillis: Long,
)

// KMK -->
/** This candidate can only be opened for inspection. It is never a donor or a badge. */
@Serializable
data class RadarReview(val candidate: RadarMatch, val reason: RadarReviewReason)

internal data class RadarScanResult(
    val match: RadarMatch?,
    val review: RadarReview?,
    val cached: Boolean = false,
    val reasons: Map<String, Int>? = null,
    val incomplete: Boolean = false,
) {
    val dataPath: String
        get() = when {
            cached -> "cache"
            review != null -> "review"
            match != null -> "match"
            incomplete -> "partial"
            else -> "no_match"
        }
}

private class RadarSourceTimeout : java.net.SocketTimeoutException("Radar source timeout")

@Serializable
private data class RadarCacheEntry(
    val checkedAtMillis: Long,
    val match: RadarMatch? = null,
    val snapshotKey: String? = null,
    val review: RadarReview? = null,
)
// KMK <--

class SourceRadar(
    private val preferenceStore: PreferenceStore,
    private val sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
) {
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

    private fun readRememberedDonors(): Map<String, RememberedRadarDonor> =
        runCatching {
            json.decodeFromString<Map<String, RememberedRadarDonor>>(
                preferenceStore.getString(DONOR_MEMORY_KEY, "{}").get(),
            )
        }.getOrDefault(emptyMap())

    private fun rememberDonor(manga: Manga, match: RadarMatch) {
        if (match.sourceId == manga.source || match.remoteUrl.isBlank()) return
        synchronized(cacheIoLock) {
            val entry = RememberedRadarDonor(
                manga.source,
                manga.url,
                match.sourceId,
                match.remoteUrl,
                match.remoteTitle,
                System.currentTimeMillis(),
            )
            val updated = (readRememberedDonors() + (manga.id.toString() to entry))
                .entries.sortedByDescending { it.value.checkedAtMillis }.take(1000)
                .associate { it.key to it.value }
            preferenceStore.getString(DONOR_MEMORY_KEY, "{}").set(json.encodeToString(updated))
        }
    }

    private fun readCache(): Map<String, RadarCacheEntry> = readCacheEntries(preferenceStore)

    private fun writeCache(map: Map<String, RadarCacheEntry>): Boolean {
        val pruned = map.entries
            .sortedByDescending { it.value.checkedAtMillis }
            .take(350)
            .associate { it.key to it.value }
        if (!writeCacheEntries(pruned, preferenceStore)) return false
        refreshAheadMapFromEntries(pruned, preferenceStore)
        return true
    }

    // KMK -->
    private fun saveCache(
        manga: Manga,
        result: RadarScanResult,
        snapshotKey: String,
        expectedEpoch: Long,
        remember: Boolean,
    ): Boolean = synchronized(cacheIoLock) {
        if (cacheEpoch.get() != expectedEpoch) return@synchronized false
        val cache = readCache().toMutableMap()
        val match = result.match
        cache[manga.id.toString()] = RadarCacheEntry(
            checkedAtMillis = System.currentTimeMillis(),
            match = match,
            snapshotKey = snapshotKey,
            review = result.review,
        )
        if (!writeCache(cache)) return@synchronized false
        // Keep donor publication ordered with cache clear/ignore operations.
        if (remember && match != null) rememberDonor(manga, match)
        true
    }
    // KMK <--

    suspend fun scanIfNeeded(
        manga: Manga,
        force: Boolean = false,
        replacementMode: Boolean = false,
        automatic: Boolean = !force,
    ): RadarMatch? = scanWithDetails(manga, force, replacementMode, automatic)?.match

    // KMK -->
    internal suspend fun scanWithDetails(
        manga: Manga,
        force: Boolean = false,
        replacementMode: Boolean = false,
        automatic: Boolean = !force,
    ): RadarScanResult? {
        suspend fun scan(): RadarScanResult? = scanLocks[(manga.id.hashCode() and Int.MAX_VALUE) % scanLocks.size].withLock {
            try {
                scanUnlocked(manga, force, replacementMode, automatic)
            } catch (e: CancellationException) {
                // Only the scan holding this title's lock may clear its progress.
                setStatus(manga.id, null)
                throw e
            }
        }
        // Batch timing is recorded once, not for every title in a large library.
        return if (batchState.value.isRunning || automatic) {
            scan()
        } else {
            TakimiTimings.measure(TakimiTimings.Metric.RADAR_SINGLE) { scan() }
        }
    }

    private suspend fun scanUnlocked(manga: Manga, force: Boolean, replacementMode: Boolean, automatic: Boolean): RadarScanResult? = withIOContext {
        // KMK <--
        if (manga.isLocal() || manga.source == MERGED_SOURCE_ID) return@withIOContext null
        if ((automatic && !isAutoScanEnabled()) || (!force && isMangaIgnored(manga.id))) return@withIOContext null
        val detectedErrMsg = detectUpdateErrorForManga(manga.id)
        val detectedCategory = detectedErrMsg?.let { classifyErrorMessage(it) }
        val effectiveReplacement = replacementMode ||
            detectedCategory == RadarErrorCategory.URL_OR_404 ||
            detectedCategory == RadarErrorCategory.DEAD_OR_MISSING_SOURCE
        val allowSameSourceFix = detectedCategory == RadarErrorCategory.URL_OR_404

        // The UI and batch caller may supply scanlator-filtered or outdated chapters.
        // KMK -->
        val initialEpoch = cacheEpoch.get()
        // KMK <--
        val initialChapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id, applyFilter = false)
        fun signature(chapters: List<Chapter>): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            fun add(value: Any?) {
                val bytes = value.toString().toByteArray(Charsets.UTF_8)
                digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
                digest.update(0.toByte())
                digest.update(bytes)
            }
            // KMK -->
            add("radar-identity-coverage-v5")
            // Installed/removed sources and pinning affect the candidate set and order.
            sourceManager.getOnlineSources().sortedBy { it.id }.forEach {
                add(it.id)
                add(it.lang)
                add(it.name)
            }
            add(sourcePreferences.pinnedSources().get().sorted())
            // KMK <--
            val bridge = TakimiChapterBridgeStore.getLinkForPrimary(manga.id)
            add(bridge?.bridgeMangaId)
            add(bridge?.bridgeSourceId)
            add(bridge?.bridgeUrl)
            add(manga.source)
            add(manga.url)
            add(manga.title)
            add(manga.ogTitle)
            add(manga.status)
            add(manga.author)
            add(manga.artist)
            add(manga.description)
            // KMK -->
            // Original aliases still participate when the synopsis has a local override.
            if (manga.ogDescription != manga.description) add(manga.ogDescription)
            // KMK <--
            add(TakimiMetadataStore.getRadarQuery(manga.id))
            add(sameLangOnlyPref.get())
            add(maxSourcesPref.get())
            add(ignoredSourcesPref.get().sorted())
            add(sourcePreferences.disabledSources().get().sorted())
            add(getPrioritySourceTokens(preferenceStore))
            chapters.sortedBy { it.id }.forEach {
                add(it.id)
                add(it.url)
                add(it.name)
                add(it.chapterNumber)
                add(it.read)
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
        val initialSignature = signature(initialChapters)
        // KMK -->
        if (cacheEpoch.get() != initialEpoch) return@withIOContext null
        // KMK <--
        suspend fun snapshotStillCurrent(): Boolean {
            if (cacheEpoch.get() != initialEpoch) return false
            val current = Injekt.get<MangaRepository>().getMangaById(manga.id) ?: return false
            if (current.source != manga.source || current.url != manga.url ||
                current.title != manga.title || current.ogTitle != manga.ogTitle ||
                current.status != manga.status || current.author != manga.author ||
                current.artist != manga.artist || current.description != manga.description ||
                // KMK -->
                current.ogDescription != manga.ogDescription || current.favorite != manga.favorite ||
                // KMK <--
                (automatic && !isAutoScanEnabled()) || (!force && isMangaIgnored(manga.id))
            ) {
                return false
            }
            return signature(Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id, applyFilter = false)) == initialSignature
        }

        val isCompletedAndRead = (
            manga.status.toInt() == SManga.COMPLETED ||
                manga.status.toInt() == SManga.PUBLISHING_FINISHED
            ) && initialChapters.isNotEmpty() && initialChapters.all { it.read }
        val localKeys = initialChapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) }
        val localWholeNumbers = RadarChapterPolicy.wholeNumbers(localKeys)
        val verifiedGapRanges = localWholeNumbers.map { it.toDouble() }
            .missingChapterRanges(includeLeading = false).filter { it.count <= 200 }
        val hasGaps = verifiedGapRanges.isNotEmpty()
        if (!force && !effectiveReplacement &&
            ((isCompletedAndRead && !hasGaps) || (initialChapters.count { !it.read } > 1 && !hasGaps))
        ) {
            return@withIOContext null
        }
        if (!force && isMangaIgnored(manga.id)) return@withIOContext null
        if (!force && !effectiveReplacement) {
            val cached = readCache()[manga.id.toString()]
            if (cached?.snapshotKey == initialSignature &&
                RadarCachePolicy.isFresh(cached.checkedAtMillis, System.currentTimeMillis(), RADAR_CACHE_TTL_MILLIS)
            ) {
                // KMK -->
                if (!snapshotStillCurrent()) return@withIOContext null
                return@withIOContext synchronized(cacheIoLock) {
                    if (cacheEpoch.get() != initialEpoch) return@synchronized null
                    setStatus(manga.id, null)
                    RadarScanResult(
                        cached.match?.takeIf { it.mangaId == manga.id },
                        cached.review?.takeIf { it.candidate.mangaId == manga.id },
                        cached = true,
                    )
                }
                // KMK <--
            }
        }
        // A one-off manual scan does not change the user's automatic-search exclusions.

        // KMK -->
        val localSeries = RadarChapterPolicy.Series(localKeys)
        val currentMax = localSeries.maximum
        var review: RadarReview? = null
        val reasons = mutableMapOf<String, Int>()
        // KMK <--
        val localMissingCount = verifiedGapRanges.sumOf { it.count }
        val localGapRanges = verifiedGapRanges
        // Reuse a persisted bridge only while its source and URL agree with the donor row.
        val knownLink = if (!force && !effectiveReplacement) {
            TakimiChapterBridgeStore.getLinkForPrimary(manga.id)
        } else {
            null
        }
        val knownDonor = knownLink?.let { link ->
            val repository = Injekt.get<MangaRepository>()
            val donor = repository.getMangaById(link.bridgeMangaId)
            donor?.takeIf {
                it.id != manga.id && it.source == link.bridgeSourceId &&
                    it.url.isNotBlank() && it.url == link.bridgeUrl &&
                    repository.getAllByUrlAndSourceId(it.url, it.source).singleOrNull()?.id == it.id
            }
        }
        val remembered = if (!force && !effectiveReplacement && knownDonor == null) {
            readRememberedDonors()[manga.id.toString()]?.takeIf {
                it.primarySource == manga.source && it.primaryUrl == manga.url &&
                    it.sourceId != manga.source && it.url.isNotBlank() &&
                    System.currentTimeMillis() - it.checkedAtMillis in 0..DONOR_MEMORY_MAX_AGE_MS
            }
        } else {
            null
        }
        val preferredDonorSource = knownDonor?.source ?: remembered?.sourceId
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

        // KMK -->
        val eligibleSources = sourceManager.getOnlineSources()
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
                    srcIdStr !in ignoredSources
            }
            // Сначала починка URL на том же сайте, затем приоритетные, затем закреплённые и популярные в библиотеке
            .sortedWith(
                compareBy<CatalogueSource> { src -> if (allowSameSourceFix && src.id == manga.source) 0 else 1 }
                    .thenBy { src -> if (src.id == preferredDonorSource) 0 else 1 }
                    .thenBy { src -> priorityRankForSourceName(src.name, priorityTokens) }
                    .thenBy { src -> if (src.id in pinnedIds) 0 else 1 }
                    .thenByDescending { src -> librarySourceCounts[src.id] ?: 0 }
                    .thenBy { src -> src.name.lowercase() },
            )
            .distinctBy { it.id }
            .toList()
        val (deferredSources, availableSources) = eligibleSources.partition { isSourceInCooldown(it.id) }
        val candidateSources = availableSources.take(maxSourcesPref.get().coerceIn(1, 30))
        // KMK <--

        if (candidateSources.isEmpty()) {
            // KMK -->
            if (deferredSources.isNotEmpty()) {
                val paused = deferredSources.size
                setStatus(manga.id, Injekt.get<Application>().stringResource(KMR.strings.takimi_radar_partial, paused))
                return@withIOContext RadarScanResult(
                    match = null,
                    review = null,
                    reasons = mapOf("checked" to 0, "matched" to 0, "failed" to 0, "deferred" to paused),
                    incomplete = true,
                )
            }
            // KMK <--
            setStatus(
                manga.id,
                "Нет других активных источников (язык: ${currentLang ?: "любой"}). Проверьте настройки Радара.",
            )
            return@withIOContext null
        }

        val customRadarQuery = TakimiMetadataStore.getRadarQuery(manga.id)
        val altTitles = buildList {
            if (customRadarQuery.isNotBlank()) add(customRadarQuery)
            addAll(manga.declaredAliases())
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
            return@withIOContext null
        }

        val candidateTitles = manga.workTitles()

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

        val knownSource = if (allowSameSourceFix) {
            candidateSources.firstOrNull { it.id == manga.source }
        } else {
            candidateSources.firstOrNull { it.id == preferredDonorSource }
        }
        // KMK -->
        val stopAfterPriority = !effectiveReplacement && localGapRanges.isEmpty() && priorityTokens.isNotEmpty()
        val remaining = candidateSources.filterNot { it.id == knownSource?.id }
        val batches = listOfNotNull(knownSource?.let { listOf(it) }) + remaining.radarSourceBatches(
            manual = force && !automatic && !batchState.value.isRunning,
            canStopAfterPair = stopAfterPriority,
        ) { source ->
            try {
                source.baseUrl.toHttpUrlOrNull()?.host?.trimEnd('.')?.removePrefix("www.")?.takeIf { it.isNotBlank() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        // KMK <--
        for ((batchIndex, batch) in batches.withIndex()) {
            val confirmed = bestMatch
            if (!force && !effectiveReplacement && confirmed != null) {
                val coversGaps = localGapRanges.all { range ->
                    (range.first..range.last).all { it in confirmed.coveredMissingChapters }
                }
                val needsContinuation = !isCompletedAndRead && initialChapters.count { !it.read } <= 1
                if (coversGaps && (!needsContinuation || confirmed.aheadBy > 0)) break
            }
            // KMK -->
            if (stopAfterPriority && bestMatch != null) {
                val allNonPriority = batch.all { priorityRankForSourceName(it.name, priorityTokens) == Int.MAX_VALUE }
                if (allNonPriority) break
            }
            // KMK <--
            if (!force && batchIndex > 0) delay(RADAR_REQUEST_DELAY_MILLIS)
            val batchResults = LibraryUpdateJob.withRadarNetworkAccess(automatic = automatic) {
                if (!snapshotStillCurrent()) return@withRadarNetworkAccess null
                coroutineScope {
                    batch.map { candidateSource ->
                        async {
                            var sourceError: Exception? = null
                            var completedNormally = false
                            val remoteHit = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                                try {
                                    val donor = knownDonor?.takeIf {
                                        it.source == candidateSource.id &&
                                            TakimiChapterBridgeStore.getLinkForPrimary(manga.id) == knownLink
                                    }
                                    val preferredHit = if (donor != null) {
                                        val remote = SManga.create().apply {
                                            url = donor.url
                                            title = donor.ogTitle
                                            thumbnail_url = donor.thumbnailUrl
                                        }
                                        val detail = radarRequest(candidateSource.id) {
                                            candidateSource.getMangaUpdate(
                                                manga = remote,
                                                chapters = emptyList(),
                                                fetchDetails = true,
                                                fetchChapters = false,
                                            ).manga
                                        }
                                        if (detail.url == donor.url &&
                                            confirmedIdentity(detail, candidateTitles, manga.author, manga.artist) &&
                                            TakimiChapterBridgeStore.getLinkForPrimary(manga.id) == knownLink
                                        ) {
                                            fetchRemoteChapterHit(candidateSource, detail, donor.title, currentMax)
                                        } else {
                                            null
                                        }
                                    } else if (remembered?.sourceId == candidateSource.id) {
                                        val remote = SManga.create().apply {
                                            url = remembered.url
                                            title = remembered.title
                                        }
                                        val detail = radarRequest(candidateSource.id) {
                                            candidateSource.getMangaUpdate(
                                                manga = remote,
                                                chapters = emptyList(),
                                                fetchDetails = true,
                                                fetchChapters = false,
                                            ).manga
                                        }
                                        val valid = detail.url == remembered.url &&
                                            confirmedIdentity(detail, candidateTitles, manga.author, manga.artist)
                                        if (valid) fetchRemoteChapterHit(candidateSource, detail, detail.title, currentMax) else null
                                    } else {
                                        null
                                    }
                                    val res = preferredHit ?: findRemoteMaxChapter(
                                        source = candidateSource,
                                        searchQueries = searchQueries,
                                        expectedTitles = candidateTitles,
                                        expectedAuthor = manga.author,
                                        expectedArtist = manga.artist,
                                        currentMaxChapter = currentMax,
                                        excludeUrl = if (candidateSource.id == manga.source) manga.url else null,
                                    )
                                    completedNormally = true
                                    res
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: SourceRateLimiter.SourceCooldownException) {
                                    sourceError = e
                                    null
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    sourceError = e
                                    null
                                }
                            }
                            if (!completedNormally && sourceError == null) {
                                // KMK -->
                                sourceError = RadarSourceTimeout()
                                // KMK <--
                            }
                            Triple(candidateSource, sourceError, remoteHit)
                        }
                    }.awaitAll()
                }
            } ?: run {
                setStatus(manga.id, "Список глав изменился; проверка отложена")
                return@withIOContext null
            }

            for ((candidateSource, sourceError, remoteHit) in batchResults) {
                currentCoroutineContext().ensureActive()
                checkedSources++
                if (sourceError != null) {
                    val errorReason = shortErrorLabel(sourceError)
                    failedSources++
                    // KMK -->
                    val cause = if (sourceError is RadarSourceTimeout) "deadline" else SourceFailureSignal.remoteReason(sourceError)
                    val label = "source_$cause"
                    reasons[label] = (reasons[label] ?: 0) + 1
                    // KMK <--
                    if (errorDetails.size < 4) {
                        errorDetails.add("${candidateSource.name} ($errorReason)")
                    }
                    recordSourceFailure(candidateSource.id, candidateSource.name, sourceError)
                    continue
                } else {
                    recordSourceSuccess(candidateSource.id)
                }
                if (remoteHit == null) {
                    // KMK -->
                    reasons["unmatched"] = (reasons["unmatched"] ?: 0) + 1
                    // KMK <--
                    if (emptyDetails.size < 4) {
                        emptyDetails.add(candidateSource.name)
                    }
                    continue
                }
                matchedSources++
                // KMK -->
                val remoteMax = remoteHit.series.maximum
                val remoteSManga = remoteHit.manga
                val coveredMissing = if (hasGaps) {
                    RadarChapterPolicy.wholeNumbers(remoteHit.keys)
                        .filter { number -> localGapRanges.any { number in it.first..it.last } }.sorted()
                } else {
                    emptyList()
                }
                // KMK <--
                if (remoteMax > highestRemoteSeen) {
                    highestRemoteSeen = remoteMax
                }
                if (matchedDetails.size < 4) {
                    val chStr = if (remoteMax % 1.0 == 0.0) remoteMax.toInt().toString() else remoteMax.toString()
                    matchedDetails.add("${candidateSource.name} ($chStr)")
                }

                val diff = remoteMax - currentMax
                val isSameSourceFix = allowSameSourceFix && candidateSource.id == manga.source && remoteSManga.url != manga.url
                // KMK -->
                val continuation = localSeries.continuationIn(remoteHit.series)
                val verifiedAhead = continuation.count
                fun candidate(displaySourceName: String) = RadarMatch(
                    mangaId = manga.id,
                    sourceId = candidateSource.id,
                    sourceName = displaySourceName,
                    queryTitle = searchTitle,
                    currentMaxChapter = currentMax,
                    remoteMaxChapter = remoteMax,
                    aheadBy = verifiedAhead,
                    checkedAtMillis = System.currentTimeMillis(),
                    remoteUrl = remoteSManga.url,
                    remoteTitle = remoteSManga.title.ifBlank { searchTitle },
                    remoteThumbnailUrl = remoteSManga.thumbnail_url,
                    coveredMissingChapters = coveredMissing,
                )
                val reason = continuation.review
                if (remoteMax <= currentMax) {
                    val label = if (remoteMax == currentMax) "same_max" else "behind"
                    reasons[label] = (reasons[label] ?: 0) + 1
                }
                if (reason != null) {
                    val label = reason.name.lowercase()
                    reasons[label] = (reasons[label] ?: 0) + 1
                    if (remoteMax > (review?.candidate?.remoteMaxChapter ?: 0.0) && remoteSManga.url.isNotBlank()) {
                        review = RadarReview(candidate(candidateSource.name), reason)
                    }
                }
                // KMK <--
                val normalAheadHit = verifiedAhead > 0
                val gapFillHit = coveredMissing.isNotEmpty()
                val replacementHit = effectiveReplacement &&
                    (!automatic || RadarChapterPolicy.coversBoundary(localKeys, remoteHit.keys)) &&
                    (
                        isSameSourceFix || currentMax <= 0.0 ||
                            (remoteMax >= currentMax * 0.75 && (diff < 1.0 || isSaneChapterJump(currentMax, remoteMax, initialChapters.size)))
                        )
                if (normalAheadHit || gapFillHit || replacementHit) {
                    val aheadCount = verifiedAhead
                    val displaySourceName = when {
                        isSameSourceFix -> "${candidateSource.name} (новый URL)"
                        gapFillHit && aheadCount == 0 -> "${candidateSource.name} (доступно пропущенных: ${coveredMissing.size})"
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
                            coveredMissingChapters = coveredMissing,
                        ),
                    )
                    val prevBest = bestMatch
                    val isBetter = prevBest == null ||
                        (isSameSourceFix && prevBest.sourceId != manga.source && remoteMax >= currentMax - 0.5) ||
                        (!isSameSourceFix && prevBest.sourceId != manga.source && aheadCount > prevBest.aheadBy) ||
                        (aheadCount == prevBest.aheadBy && coveredMissing.size > prevBest.coveredMissingChapters.size) ||
                        (aheadCount == prevBest.aheadBy && coveredMissing.size == prevBest.coveredMissingChapters.size && remoteMax > prevBest.remoteMaxChapter)
                    if (isBetter) {
                        bestMatch = candidate(displaySourceName)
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
                    .thenByDescending { it.coveredMissingChapters.size }
                    .thenByDescending { it.remoteMaxChapter },
            )
            .take(3)
        if (bestMatch != null && topAlternatives.isNotEmpty()) {
            bestMatch = bestMatch.copy(alternatives = topAlternatives)
        }

        // KMK -->
        val unavailable = failedSources + deferredSources.size
        if (deferredSources.isNotEmpty()) reasons["deferred"] = deferredSources.size
        // KMK <--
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
            // KMK -->
            val headline = when {
                unavailable > 0 -> Injekt.get<Application>().stringResource(KMR.strings.takimi_radar_partial, unavailable)
                !effectiveReplacement && !hasGaps && matchedSources > 0 && highestRemoteSeen <= currentMax ->
                    Injekt.get<Application>().stringResource(KMR.strings.takimi_radar_up_to_date)
                else -> null
            }
            setStatus(manga.id, if (headline == null) fullStatus else "$headline\n$fullStatus")
            // KMK <--
        }

        // Publication is local cache work, not another network request. Recheck
        // the snapshot and epoch without waiting for the network quiet period.
        if (!snapshotStillCurrent()) {
            setStatus(manga.id, "Список глав изменился; результат проверки устарел")
            return@withIOContext null
        }
        // KMK -->
        currentCoroutineContext().ensureActive()
        val result = RadarScanResult(
            bestMatch,
            review.takeIf { bestMatch == null },
            reasons = reasons + mapOf("checked" to checkedSources, "matched" to matchedSources, "failed" to failedSources),
            incomplete = unavailable > 0,
        )
        // A partial or failed scan is not proof that no donor exists.
        if (bestMatch != null || RadarCachePolicy.canCacheNegative(checkedSources, candidateSources.size, failedSources, deferredSources.size)) {
            if (!saveCache(manga, result, initialSignature, initialEpoch, remember = !effectiveReplacement)) {
                return@withIOContext null
            }
        }
        synchronized(cacheIoLock) { result.takeIf { cacheEpoch.get() == initialEpoch } }
        // KMK <--
    }

    private fun shortErrorLabel(e: Throwable): String {
        val signal = SourceFailureSignal.from(e)
        val msg = e.message.orEmpty()
        return when {
            signal.deferred -> "Отложено: cooldown"
            signal.rateLimited -> "HTTP 429 лимит"
            signal.challenge -> "Cloudflare"
            signal.authentication -> "Требуется авторизация"
            signal.httpCode != null -> "HTTP ${signal.httpCode}"
            msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) -> "Таймаут"
            msg.contains("Unable to resolve host", ignoreCase = true) -> "Нет сети/DNS"
            msg.contains("SSL", ignoreCase = true) || msg.contains("Cert", ignoreCase = true) -> "SSL"
            else -> e::class.simpleName?.removeSuffix("Exception")?.take(14) ?: "Ошибка"
        }
    }

    private fun isSourceRestriction(error: Throwable): Boolean {
        val signal = SourceFailureSignal.from(error)
        return signal.deferred || signal.authentication || signal.challenge || signal.rateLimited || signal.httpCode in setOf(401, 403, 429, 451)
    }

    // Extension calls may perform multiple HTTP requests internally. This gate
    // limits logical operations; HTTP-level limiting is a separate concern.
    private suspend fun <T> radarRequest(sourceId: Long, block: suspend () -> T): T =
        SourceRateLimiter.withPermitOrDefer(sourceId, SourceRequestPriority.BACKGROUND) {
            try {
                // KMK --> In-flight lookups can be shared. Bind their sockets to the producer, not its first waiter.
                LibraryCallCancellation.duringFetch(block = block)
                // KMK <--
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                SourceRateLimiter.onRequestFailure(sourceId, SourceFailureSignal.from(e))
                throw e
            }
        }

    private suspend fun <T> retryOnceOnIoError(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // KMK --> Do not consume another socket timeout or retry a cancelled network call.
            currentCoroutineContext().ensureActive()
            if (SourceFailureSignal.isTimeout(e) || SourceFailureSignal.from(e).stopImmediateRetry || isSourceRestriction(e)) throw e
            // KMK <--
            delay(750L)
            block()
        }
    }

    private fun isLikelyWrongEdition(candidateTitle: String, expectedTitles: List<String>): Boolean {
        // KMK -->
        val candLow = candidateTitle.lowercase()
        val expLow = expectedTitles.joinToString(" ").lowercase()
        val mangaLabels = listOf("(manga)", "(манга)")
        if (mangaLabels.any { marker -> candLow.contains(marker) && !expLow.contains(marker) }) {
            return true
        }
        // KMK <--
        val candTags = extractEditionTags(candidateTitle)
        val expTags = extractEditionTags(expectedTitles.firstOrNull().orEmpty())
        return candTags != expTags
    }

    // KMK -->
    private data class RemoteChapterHit(
        val series: RadarChapterPolicy.Series,
        val manga: SManga,
        val keys: List<ChapterIdentity.Key>,
    )
    // KMK <--

    private suspend fun findRemoteMaxChapter(
        source: CatalogueSource,
        searchQueries: List<String>,
        expectedTitles: List<String>,
        expectedAuthor: String?,
        expectedArtist: String?,
        currentMaxChapter: Double,
        excludeUrl: String? = null,
    ): RemoteChapterHit? {
        var matchedSManga: SManga? = null
        var matchedQuery = searchQueries.firstOrNull().orEmpty()
        val referenceTitles = expectedTitles.filter { it.isNotBlank() }.distinct()
        val checkedDetails = HashSet<String>()
        var detailsBudget = 3

        var lastError: Throwable? = null
        var anyQuerySucceeded = false
        val filters = runCatching { source.getFilterList() }.getOrElse { FilterList() }

        for ((qIndex, query) in searchQueries.withIndex()) {
            if (qIndex > 0) {
                delay(250L)
            }
            val page = try {
                retryOnceOnIoError {
                    radarRequest(source.id) { source.getSearchManga(page = 1, query = query, filters = filters) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SourceRateLimiter.SourceCooldownException || SourceFailureSignal.isTimeout(e) || isSourceRestriction(e)) throw e
                lastError = e
                continue
            }
            anyQuerySucceeded = true
            val validMangas = page.mangas.filterNot { it.url.isBlank() || (excludeUrl != null && it.url == excludeUrl) || isLikelyWrongEdition(it.title, expectedTitles) }
            if (validMangas.isEmpty()) continue

            val ranked = validMangas.distinctBy { it.url }
                .map { candidate -> candidate to titleMatchScore(candidate, referenceTitles) }
                .sortedByDescending { it.second }
            fun creatorConflict(candidate: SManga): Boolean =
                TakimiTitleEngine.compareCreators(expectedAuthor, candidate.author) == TakimiTitleEngine.CreatorMatch.CONFLICT ||
                    TakimiTitleEngine.compareCreators(expectedArtist, candidate.artist) == TakimiTitleEngine.CreatorMatch.CONFLICT

            val exactHits = ranked.filter { it.second >= 0.98 && !creatorConflict(it.first) }
            // Multiple equally plausible cards are not safe to select automatically.
            if (exactHits.size > 1) return null
            val directHit = exactHits.singleOrNull()?.first
            var found: SManga? = null
            if (directHit != null) {
                // Search cards can be incomplete or misleading; confirm the actual details at the same URL.
                if (detailsBudget <= 0) return null
                detailsBudget--
                val detail = radarRequest(source.id) {
                    source.getMangaUpdate(
                        manga = directHit,
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = false,
                    ).manga
                }
                if (detail.url == directHit.url && confirmedIdentity(detail, referenceTitles, expectedAuthor, expectedArtist)) {
                    found = detail
                } else {
                    return null
                }
            } else {
                // Search results often omit alternative titles. Inspect only a bounded
                // number of plausible candidates, never accept fuzzy similarity alone.
                val confirmed = mutableListOf<SManga>()
                for ((candidate, score) in ranked.take(3)) {
                    if (detailsBudget <= 0) break
                    if (score < 0.4 || !checkedDetails.add(candidate.url)) continue
                    detailsBudget--
                    delay(250L)
                    val detail = try {
                        radarRequest(source.id) {
                            source.getMangaUpdate(
                                manga = candidate,
                                chapters = emptyList(),
                                fetchDetails = true,
                                fetchChapters = false,
                            ).manga
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e is SourceRateLimiter.SourceCooldownException || SourceFailureSignal.isTimeout(e) || isSourceRestriction(e)) throw e
                        continue
                    }
                    if (detail.url == candidate.url && detail.url != excludeUrl &&
                        confirmedIdentity(detail, referenceTitles, expectedAuthor, expectedArtist)
                    ) {
                        confirmed.add(detail)
                    }
                }
                val unique = confirmed.distinctBy { it.url }
                if (unique.size > 1) return null
                found = unique.singleOrNull()
            }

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
        return fetchRemoteChapterHit(source, targetManga, matchedQuery, currentMaxChapter)
    }

    private suspend fun fetchRemoteChapterHit(
        source: CatalogueSource,
        targetManga: SManga,
        matchedQuery: String,
        currentMaxChapter: Double,
    ): RemoteChapterHit? {
        // Only radar's read-only, empty-existing-chapters requests share results.
        // Incremental updates with existing chapter state are deliberately separate.
        val key = RadarChapterRequestKey(
            source,
            listOf(
                targetManga.url, targetManga.title, targetManga.originalTitle,
                targetManga.author, targetManga.originalAuthor, targetManga.artist, targetManga.originalArtist,
                targetManga.thumbnail_url, targetManga.originalThumbnailUrl,
                targetManga.description, targetManga.originalDescription,
                targetManga.genre, targetManga.originalGenre, targetManga.status, targetManga.originalStatus,
                targetManga.update_strategy, targetManga.initialized, targetManga.memo,
            ),
        )
        val chapters = radarChapterRequests.await(key) {
            retryOnceOnIoError {
                radarRequest(source.id) {
                    source.getMangaUpdate(
                        manga = targetManga,
                        chapters = emptyList(),
                        fetchDetails = false,
                        fetchChapters = true,
                    ).chapters.map { it.name to it.chapter_number.toDouble() }
                }
            }
        }
        if (chapters.isEmpty()) return null

        val titleForParse = targetManga.title.ifBlank { matchedQuery }
        val parsedPairs = chapters.map { (name, rawNum) ->
            val num = if (rawNum > 0.0) {
                rawNum
            } else {
                ChapterRecognition.parseChapterNumber(
                    mangaTitle = titleForParse,
                    chapterName = name,
                    chapterNumber = null,
                )
            }
            name to num
        }

        val keys = parsedPairs.map { (name, number) -> ChapterIdentity.identify(name, number) }
            .filterNot { key ->
                val number = key.number?.toDouble()
                number != null && number in 2018.0..2030.0 && max(currentMaxChapter, chapters.size.toDouble()) < 250.0
            }
        // KMK -->
        val series = RadarChapterPolicy.Series(keys)
        return if (series.maximum > 0.0) RemoteChapterHit(series, targetManga, keys) else null
        // KMK <--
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

    private fun candidateIdentityTitles(candidate: SManga): List<String> =
        (
            listOf(candidate.title, candidate.originalTitle) +
                TakimiTitleEngine.aliases(candidate.description, candidate.originalDescription)
            )
            .filter { TakimiTitleEngine.normalize(it).length >= 2 }
            .distinct()

    private fun confirmedIdentity(candidate: SManga, expectedTitles: List<String>, author: String?, artist: String?): Boolean =
        candidate.url.isNotBlank() && !isLikelyWrongEdition(candidate.title, expectedTitles) &&
            RadarIdentityPolicy.accepts(
                expectedTitles,
                candidateIdentityTitles(candidate),
                author,
                candidate.author,
                artist,
                candidate.artist,
            )

    private fun titleMatchScore(candidate: SManga, expectedTitles: List<String>): Double {
        val titles = candidateIdentityTitles(candidate)
        return titles.maxOfOrNull { title ->
            expectedTitles.maxOfOrNull { expected ->
                TakimiTitleEngine.similarity(title, expected).score
            } ?: 0.0
        } ?: 0.0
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

    private fun normalizeTitle(raw: String): String = TakimiTitleEngine.normalize(raw)

    @Immutable
    data class RadarBatchState(
        val isRunning: Boolean = false,
        val processed: Int = 0,
        val total: Int = 0,
        val foundAhead: Int = 0,
    )

    suspend fun verifyReplacementIdentity(manga: Manga, sourceId: Long, url: String, title: String): Boolean {
        if (url.isBlank() || (sourceId == manga.source && url == manga.url)) return false
        val source = sourceManager.get(sourceId) as? CatalogueSource ?: return false
        if (sourceId.toString() in ignoredSourcesPref.get() ||
            sourceId.toString() in sourcePreferences.disabledSources().get() ||
            isSourceInCooldown(sourceId)
        ) {
            return false
        }
        val expectedTitles = manga.workTitles()
        val remote = SManga.create().apply {
            this.url = url
            this.title = title
        }
        val detail = LibraryUpdateJob.withRadarNetworkAccess(automatic = false) {
            withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                radarRequest(sourceId) {
                    source.getMangaUpdate(
                        manga = remote,
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = false,
                    ).manga
                }
            }
        } ?: return false
        // KMK -->
        // Extensions or their availability may change while the request is in flight.
        currentCoroutineContext().ensureActive()
        return sourceManager.get(sourceId) === source &&
            sourceId.toString() !in ignoredSourcesPref.get() &&
            sourceId.toString() !in sourcePreferences.disabledSources().get() &&
            !isSourceInCooldown(sourceId) &&
            detail.url == url &&
            confirmedIdentity(detail, expectedTitles, manga.author, manga.artist)
        // KMK <--
    }

    suspend fun findRepairCandidate(
        manga: Manga,
        localChapters: List<Chapter>,
        trySameSourceFirst: Boolean,
        automatic: Boolean = true,
        // KMK -->
        sameSourceOnly: Boolean = false,
        // KMK <--
    ): RadarRepairCandidate? = findRepairCandidates(
        manga = manga,
        localChapters = localChapters,
        trySameSourceFirst = trySameSourceFirst,
        maxCandidates = 1,
        automatic = automatic,
        // KMK -->
        sameSourceOnly = sameSourceOnly,
        // KMK <--
    ).firstOrNull()

    suspend fun findRepairCandidates(
        manga: Manga,
        localChapters: List<Chapter>,
        trySameSourceFirst: Boolean,
        maxCandidates: Int = 3,
        automatic: Boolean = true,
        // KMK -->
        requestedChapter: ChapterIdentity.Key? = null,
        sameSourceOnly: Boolean = false,
        // KMK <--
    ): List<RadarRepairCandidate> = scanLocks[(manga.id.hashCode() and Int.MAX_VALUE) % scanLocks.size].withLock {
        if (automatic && (!isAutoScanEnabled() || isMangaIgnored(manga.id))) return@withLock emptyList()
        // KMK -->
        TakimiTimings.measure(TakimiTimings.Metric.REPAIR_SEARCH, maxCandidates) {
            findRepairCandidatesUnlocked(
                manga,
                localChapters,
                trySameSourceFirst,
                maxCandidates,
                automatic,
                requestedChapter,
                sameSourceOnly = sameSourceOnly,
            )
        }
        // KMK <--
    }

    private suspend fun findRepairCandidatesUnlocked(
        manga: Manga,
        localChapters: List<Chapter>,
        trySameSourceFirst: Boolean,
        maxCandidates: Int,
        automatic: Boolean,
        // KMK -->
        requestedChapter: ChapterIdentity.Key?,
        sameSourceOnly: Boolean,
    ): List<RadarRepairCandidate> = withIOContext {
        fun includesRequested(hit: RemoteChapterHit): Boolean {
            val key = requestedChapter ?: return true
            val group = hit.keys.filter { it.number == key.number }
            return group.any { ChapterIdentity.compare(key, it) == ChapterIdentity.Match.EXACT } ||
                ChapterIdentity.completeParts(key, group)
        }
        // KMK <--
        if (manga.isLocal() || manga.source == MERGED_SOURCE_ID) return@withIOContext emptyList()

        // KMK -->
        val repairEpoch = cacheEpoch.get()
        fun configuration() = listOf(
            sameLangOnlyPref.get(),
            maxSourcesPref.get(),
            ignoredSourcesPref.get().toSet(),
            sourcePreferences.disabledSources().get().toSet(),
            sourcePreferences.pinnedSources().get().toSet(),
            getPrioritySourceTokens(preferenceStore),
            TakimiMetadataStore.getRadarQuery(manga.id),
            sourceManager.getOnlineSources().map { Triple(it.id, it.lang, it.name) }.sortedBy { it.first },
        )
        val initialConfiguration = configuration()
        fun permissionCurrent(): Boolean =
            cacheEpoch.get() == repairEpoch &&
                (!automatic || (isAutoScanEnabled() && !isMangaIgnored(manga.id))) &&
                configuration() == initialConfiguration
        // KMK <--
        fun sourceAllowed(id: Long): Boolean =
            id.toString() !in ignoredSourcesPref.get() &&
                id.toString() !in sourcePreferences.disabledSources().get() &&
                !isSourceInCooldown(id) && sourceManager.get(id) != null
        if (!permissionCurrent()) return@withIOContext emptyList()
        val localKeys = localChapters.map { ChapterIdentity.identify(it.name, it.chapterNumber) }
        val currentMax = RadarChapterPolicy.maximum(localKeys) ?: 0.0
        val customRadarQuery = TakimiMetadataStore.getRadarQuery(manga.id)
        val altTitles = buildList {
            if (customRadarQuery.isNotBlank()) add(customRadarQuery)
            addAll(manga.declaredAliases())
        }.distinct()
        val baseSearchQueries = buildSearchQueries(manga.ogTitle, manga.title, altTitles)
        val searchQueries = if (customRadarQuery.isNotBlank()) {
            val noYo = customRadarQuery.replace('ё', 'е').replace('Ё', 'Е')
            (listOf(noYo, customRadarQuery) + baseSearchQueries).distinct().take(7)
        } else {
            baseSearchQueries
        }
        if (searchQueries.isEmpty()) return@withIOContext emptyList()

        val candidateTitles = manga.workTitles()

        val found = mutableListOf<RadarRepairCandidate>()

        // Step 1: Try repairing broken URL on the SAME source first
        // KMK -->
        if (trySameSourceFirst || sameSourceOnly) {
            // KMK <--
            val sameSource = sourceManager.get(manga.source) as? CatalogueSource
            if (sameSource != null && sourceAllowed(sameSource.id)) {
                val sameHit = LibraryUpdateJob.withRadarNetworkAccess(automatic) {
                    withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                        runCatching {
                            findRemoteMaxChapter(
                                source = sameSource,
                                searchQueries = searchQueries,
                                expectedTitles = candidateTitles,
                                expectedAuthor = manga.author,
                                expectedArtist = manga.artist,
                                currentMaxChapter = currentMax,
                                excludeUrl = manga.url,
                            )
                        }.onFailure {
                            if (it is CancellationException) throw it
                            currentCoroutineContext().ensureActive()
                            if (it !is Exception) throw it
                            recordSourceFailure(sameSource.id, sameSource.name, it)
                        }.getOrNull()
                    }
                }
                // KMK -->
                if (sameHit != null && includesRequested(sameHit) && sameHit.manga.url.isNotBlank() && sameHit.manga.url != manga.url &&
                    (!automatic || RadarChapterPolicy.coversBoundary(localKeys, sameHit.keys))
                ) {
                    val sameCandidate = RadarRepairCandidate(
                        sourceId = sameSource.id,
                        sourceName = sameSource.name,
                        remoteUrl = sameHit.manga.url,
                        remoteTitle = sameHit.manga.title.ifBlank { manga.title },
                        remoteThumbnailUrl = sameHit.manga.thumbnail_url,
                        remoteMaxChapter = sameHit.series.maximum,
                        // KMK <--
                        isSameSourceUrlFix = true,
                    )
                    if (!permissionCurrent()) return@withIOContext emptyList()
                    if (!sourceAllowed(sameSource.id) || sourceManager.get(sameSource.id) !== sameSource) {
                        return@withIOContext emptyList()
                    }
                    if (maxCandidates <= 1) {
                        return@withIOContext listOf(sameCandidate)
                    }
                    found.add(sameCandidate)
                }
            }
        }

        // KMK -->
        if (sameSourceOnly) return@withIOContext found
        // KMK <--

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
            currentCoroutineContext().ensureActive()
            if (!permissionCurrent()) return@withIOContext emptyList()
            val eligibleBatch = batch.filter { sourceAllowed(it.id) }
            if (eligibleBatch.isEmpty()) continue
            val batchHits = LibraryUpdateJob.withRadarNetworkAccess(automatic) {
                coroutineScope {
                    eligibleBatch.map { src ->
                        async {
                            val hit = withTimeoutOrNull(RADAR_PER_SOURCE_TIMEOUT_MILLIS) {
                                runCatching {
                                    findRemoteMaxChapter(
                                        source = src,
                                        searchQueries = searchQueries,
                                        expectedTitles = candidateTitles,
                                        expectedAuthor = manga.author,
                                        expectedArtist = manga.artist,
                                        currentMaxChapter = currentMax,
                                    )
                                }.onFailure {
                                    if (it is CancellationException) throw it
                                    currentCoroutineContext().ensureActive()
                                    if (it !is Exception) throw it
                                    recordSourceFailure(src.id, src.name, it)
                                }.onSuccess {
                                    recordSourceSuccess(src.id)
                                }.getOrNull()
                            }
                            src to hit
                        }
                    }.awaitAll()
                }
            }

            for ((src, hit) in batchHits) {
                // KMK -->
                if (hit == null || !includesRequested(hit) || sourceManager.get(src.id) !== src || !sourceAllowed(src.id)) continue
                // KMK <--
                // KMK -->
                val remoteMax = hit.series.maximum
                val remoteSManga = hit.manga
                // KMK <--
                if (remoteSManga.url.isBlank()) continue
                if (automatic && !RadarChapterPolicy.coversBoundary(localKeys, hit.keys)) continue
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

            val strongCount = found.count { requestedChapter != null || currentMax <= 0.0 || it.remoteMaxChapter >= currentMax }
            if (strongCount >= maxCandidates) {
                // KMK --> With no preference list the first complete batch is sufficient.
                if (priorityTokens.isEmpty() || batch.all { priorityRankForSourceName(it.name, priorityTokens) == Int.MAX_VALUE }) break
                // KMK <--
            }
        }

        if (!permissionCurrent()) return@withIOContext emptyList()
        found
            .filter { sourceAllowed(it.sourceId) }
            .distinctBy { it.sourceId to it.remoteUrl }
            .sortedWith(
                compareByDescending<RadarRepairCandidate> { it.isSameSourceUrlFix }
                    .thenByDescending { it.remoteMaxChapter },
            )
            .take(maxCandidates.coerceAtLeast(1))
    }

    companion object {
        const val CACHE_PREF_KEY = "takimisu_source_radar_cache_v4"
        private const val DONOR_MEMORY_KEY = "takimisu_radar_donor_memory_v1"
        private const val DONOR_MEMORY_MAX_AGE_MS = 90L * 24L * 60L * 60L * 1000L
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
        private val scanLocks = Array(64) { Mutex() }
        private val cacheEpoch = java.util.concurrent.atomic.AtomicLong(0)
        private val brokenErrorsByManga = ConcurrentHashMap<Long, String>()
        private val repairEvidence = RepairEvidence()

        // Deliberately forget evidence on process restart; never trust old DB messages alone.
        internal fun startRepairProbe(mangaId: Long, sourceId: Long, url: String): RepairEvidence.Probe? =
            repairEvidence.startProbe(mangaId, sourceId, url, android.os.SystemClock.elapsedRealtime())

        internal fun completeRepairProbe(probe: RepairEvidence.Probe, category: RadarErrorCategory?): RepairEvidence.Lease? =
            repairEvidence.completeProbe(probe, category, android.os.SystemClock.elapsedRealtime())

        internal fun abandonRepairProbe(probe: RepairEvidence.Probe) = repairEvidence.abandonProbe(probe)

        internal fun isAutomaticRepairCurrent(lease: RepairEvidence.Lease): Boolean = repairEvidence.isCurrent(lease)

        internal fun commitAutomaticRepair(lease: RepairEvidence.Lease, commit: () -> Boolean): Boolean =
            repairEvidence.commitIfCurrent(lease, commit)

        internal fun finishAutomaticRepair(lease: RepairEvidence.Lease) = repairEvidence.finish(lease)

        fun markBrokenError(mangaId: Long, message: String) {
            if (mangaId > 0L && message.isNotBlank()) {
                brokenErrorsByManga[mangaId] = message
            }
        }

        fun clearBrokenError(mangaId: Long) {
            brokenErrorsByManga.remove(mangaId)
            repairEvidence.clear(mangaId)
        }

        fun classifyErrorMessage(rawMessage: String): RadarErrorCategory =
            RadarErrorPolicy.repairCategory(rawMessage)

        suspend fun detectUpdateErrorForManga(mangaId: Long): String? {
            brokenErrorsByManga[mangaId]?.let { return it }
            return runCatching {
                // KMK --> A single indexed lookup also keeps the error and message in one snapshot.
                Injekt.get<GetLibraryUpdateErrors>().favoriteMessage(mangaId)
                // KMK <--
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        }

        // KMK -->
        fun extractEditionTags(raw: String): Set<String> = TakimiTitleEngine.editionTags(raw)
        // KMK <--

        fun extractFallbackQueriesForManga(manga: Manga): List<String> {
            val custom = TakimiMetadataStore.getRadarQuery(manga.id)
            val alts = manga.declaredAliases()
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
                if (!file.exists() && !File(file.path + ".bak").exists() &&
                    !File(file.path + ".new").exists()
                ) {
                    val legacyRaw = preferenceStore.getString(CACHE_PREF_KEY, "").get()
                    if (legacyRaw.length > 2) {
                        runCatching {
                            val entries = cacheJson.decodeFromString<Map<String, RadarCacheEntry>>(legacyRaw)
                            if (writeCacheEntries(entries, preferenceStore)) {
                                preferenceStore.getString(CACHE_PREF_KEY, "{}").set("{}")
                            }
                        }.onFailure { Log.e("SourceRadar", "Legacy cache migration failed") }
                    }
                }
            }
        }

        // KMK -->
        private fun readCacheEntries(preferenceStore: PreferenceStore): Map<String, RadarCacheEntry> {
            val raw = readRawCache(preferenceStore)
            if (raw.isEmpty()) return raw
            val ignored = preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet()).get()
            val sources = preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet()).get()
            if (ignored.isEmpty() && sources.isEmpty()) return raw
            return buildMap {
                for ((key, entry) in raw) {
                    if (key in ignored || entry.review?.candidate?.sourceId?.let { it.toString() in sources } == true) continue
                    val match = entry.match
                    if (match == null || sources.isEmpty()) {
                        put(key, entry)
                    } else if (match.sourceId.toString() !in sources) {
                        put(key, entry.copy(match = match.copy(alternatives = match.alternatives.filterNot { it.sourceId.toString() in sources })))
                    }
                }
            }
        }

        private fun readRawCache(preferenceStore: PreferenceStore): Map<String, RadarCacheEntry> {
            synchronized(cacheFileLock) {
                val file = cacheFile
                val raw = if (file != null && (
                        file.exists() || File(file.path + ".bak").exists() ||
                            File(file.path + ".new").exists()
                        )
                ) {
                    runCatching { AtomicFile(file).readFully().toString(Charsets.UTF_8) }
                        .onFailure { Log.e("SourceRadar", "Cannot read radar cache") }
                        .getOrDefault("")
                } else {
                    preferenceStore.getString(CACHE_PREF_KEY, "{}").get()
                }
                if (raw.isBlank() || raw == "{}") return emptyMap()
                return runCatching {
                    cacheJson.decodeFromString<Map<String, RadarCacheEntry>>(raw)
                }.getOrDefault(emptyMap())
            }
        }

        // KMK <--

        private fun writeCacheEntries(
            entries: Map<String, RadarCacheEntry>,
            preferenceStore: PreferenceStore,
        ): Boolean = synchronized(cacheFileLock) {
            try {
                val payload = cacheJson.encodeToString(entries)
                val file = cacheFile
                if (file != null) {
                    val atomic = AtomicFile(file)
                    // KMK -->
                    check(
                        VerifiedPayloadWriter.write(
                            payload.toByteArray(Charsets.UTF_8),
                            atomic::startWrite,
                            atomic::finishWrite,
                            atomic::failWrite,
                            atomic::readFully,
                        ),
                    ) { "Radar cache readback failed" }
                    // KMK <--
                } else {
                    val pref = preferenceStore.getString(CACHE_PREF_KEY, "{}")
                    pref.set(payload)
                    check(pref.get() == payload) { "Cache preference write failed" }
                }
                _cacheRevision.value = _cacheRevision.value + 1
                true
            } catch (e: Exception) {
                // KMK -->
                // This is a rebuildable cache. Never resurrect a failed clear on the next screen.
                cacheFile?.let { AtomicFile(it).delete() }
                preferenceStore.getString(CACHE_PREF_KEY, "{}").set("{}")
                expiryJob?.cancel()
                _aheadMap.value = emptyMap()
                _matchMap.value = emptyMap()
                _cacheRevision.value = _cacheRevision.value + 1
                Log.e("SourceRadar", "Cannot persist radar cache")
                // KMK <--
                false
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
                cacheEpoch.incrementAndGet()
                val parsed = readCacheEntries(preferenceStore)
                val key = mangaId.toString()
                if (key in parsed) {
                    val updated = parsed - key
                    if (writeCacheEntries(updated, preferenceStore)) refreshAheadMapFromEntries(updated, preferenceStore)
                } else {
                    _aheadMap.value = _aheadMap.value - mangaId
                    _matchMap.value = _matchMap.value - mangaId
                }
            }
        }
        private const val RADAR_BATCH_NOTIFICATION_ID = -9901

        private fun isSourceInCooldown(sourceId: Long): Boolean =
            SourceRateLimiter.remainingCooldownMillis(sourceId) > 0L ||
                RadarSourceHealth.shouldSkipInBatch(sourceId)

        private fun recordSourceFailure(sourceId: Long, sourceName: String, error: Exception) {
            RadarSourceHealth.recordFailure(sourceId, sourceName, error)
        }

        private fun recordSourceSuccess(sourceId: Long) {
            RadarSourceHealth.recordSuccess(sourceId)
        }

        private val batchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private class RadarChapterRequestKey(val source: CatalogueSource, val fields: List<Any?>) {
            override fun equals(other: Any?): Boolean = other is RadarChapterRequestKey && source === other.source && fields == other.fields
            override fun hashCode(): Int = 31 * System.identityHashCode(source) + fields.hashCode()
        }
        private val radarChapterRequests = InFlightRequests<RadarChapterRequestKey, List<Pair<String, Double>>>(batchScope)
        private val _batchState = MutableStateFlow(RadarBatchState())
        val batchState: StateFlow<RadarBatchState> = _batchState.asStateFlow()

        private val _aheadMap = MutableStateFlow<Map<Long, Int>>(emptyMap())
        val aheadMap: StateFlow<Map<Long, Int>> = _aheadMap.asStateFlow()

        private val _matchMap = MutableStateFlow<Map<Long, RadarMatch>>(emptyMap())
        val matchMap: StateFlow<Map<Long, RadarMatch>> = _matchMap.asStateFlow()

        private val _lastStatusMap = MutableStateFlow<Map<Long, String>>(emptyMap())
        val lastStatusMap: StateFlow<Map<Long, String>> = _lastStatusMap.asStateFlow()

        fun setStatus(mangaId: Long, message: String?) {
            _lastStatusMap.update { current ->
                if (message.isNullOrBlank()) current - mangaId else current + (mangaId to message)
            }
        }

        @Volatile
        private var aheadMapLoaded = false

        @Volatile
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

            // KMK -->
            return parsed.asSequence()
                .filter { (key, entry) ->
                    RadarCachePolicy.isFresh(entry.checkedAtMillis, now, maxAgeMillis) &&
                        entry.match?.mangaId?.toString() == key &&
                        (entry.match?.aheadBy ?: 0) >= 1
                }
                .mapNotNull { (_, entry) -> entry.match?.mangaId }
                // KMK <--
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
                refreshAheadMapFromEntries(parsed, preferenceStore)
                aheadMapLoaded = true
            }
        }

        // KMK -->
        private var expiryJob: Job? = null

        private fun refreshAheadMapFromEntries(
            entries: Map<String, RadarCacheEntry>,
            preferenceStore: PreferenceStore,
            maxAgeMillis: Long = RADAR_CACHE_TTL_MILLIS,
        ) {
            val now = System.currentTimeMillis()
            // KMK -->
            val freshMatches = entries.asSequence()
                .filter { (key, entry) ->
                    RadarCachePolicy.isFresh(entry.checkedAtMillis, now, maxAgeMillis) &&
                        entry.match?.mangaId?.toString() == key
                }
                .mapNotNull { (_, entry) -> entry.match }
                .toList()
            // KMK <--
            _aheadMap.value = freshMatches
                .filter { it.aheadBy >= 1 }
                .associate { it.mangaId to it.aheadBy }
            _matchMap.value = freshMatches.associateBy { it.mangaId }
            expiryJob?.cancel()
            val oldest = entries.values.filter {
                it.match != null && RadarCachePolicy.isFresh(it.checkedAtMillis, now, maxAgeMillis)
            }.minOfOrNull { it.checkedAtMillis } ?: return
            // One wakeup at the next expiry, even if the user leaves the library open.
            expiryJob = batchScope.launch {
                delay(maxAgeMillis - (now - oldest) + 1L)
                synchronized(cacheIoLock) {
                    if (isActive) {
                        refreshAheadMapFromEntries(readCacheEntries(preferenceStore), preferenceStore)
                        _cacheRevision.value = _cacheRevision.value + 1
                    }
                }
            }
        }
        // KMK <--

        // KMK -->
        fun clearCache(preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                cacheEpoch.incrementAndGet()
                expiryJob?.cancel()
                val cacheCleared = writeCacheEntries(emptyMap(), preferenceStore)
                fun clearPreference(key: String): Boolean {
                    return try {
                        val pref = preferenceStore.getString(key, "{}")
                        if (pref is tachiyomi.core.common.preference.AndroidPreference<String>) {
                            pref.setCommitted("{}") && pref.get() == "{}"
                        } else {
                            pref.set("{}")
                            pref.get() == "{}"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
                val legacyCleared = clearPreference(CACHE_PREF_KEY)
                val donorsCleared = clearPreference(DONOR_MEMORY_KEY)
                _aheadMap.value = emptyMap()
                _matchMap.value = emptyMap()
                cacheCleared && legacyCleared && donorsCleared
            }
        // KMK <--

        // KMK --> A settings change and its reversal must invalidate an in-flight result.
        internal fun searchSettingsChanged() {
            cacheEpoch.incrementAndGet()
        }

        // Called on IO under cacheIoLock. Android can update its memory copy even on commit failure.
        private fun changeExclusions(
            store: PreferenceStore,
            key: String,
            change: (Set<String>) -> Set<String>,
        ): Boolean {
            val pref = store.getStringSet(key, emptySet())
            val previous = pref.get()
            val updated = change(previous)
            if (previous == updated) return true
            searchSettingsChanged()
            return try {
                val committed = if (pref is tachiyomi.core.common.preference.AndroidPreference<Set<String>>) {
                    pref.setCommitted(updated)
                } else {
                    pref.set(updated)
                    true
                }
                if (committed && pref.get() == updated) {
                    true
                } else {
                    if (pref.get() == updated) pref.set(previous)
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }

        fun ignoreManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                if (!changeExclusions(preferenceStore, IGNORED_MANGA_PREF_KEY) { it + mangaId.toString() }) return@synchronized false
                val parsed = readRawCache(preferenceStore)
                if (parsed.containsKey(mangaId.toString())) {
                    val updated = parsed - mangaId.toString()
                    if (writeCacheEntries(updated, preferenceStore)) refreshAheadMapFromEntries(readCacheEntries(preferenceStore), preferenceStore)
                }
                // Do not display an ignored title even if cache persistence failed.
                _aheadMap.value = _aheadMap.value - mangaId
                _matchMap.value = _matchMap.value - mangaId
                true
            }

        fun unignoreManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                changeExclusions(preferenceStore, IGNORED_MANGA_PREF_KEY) { it - mangaId.toString() }
            }

        fun clearIgnored(preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                changeExclusions(preferenceStore, IGNORED_MANGA_PREF_KEY) { emptySet() }
            }

        fun ignoreSource(sourceId: Long, preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                if (!changeExclusions(preferenceStore, IGNORED_SOURCES_PREF_KEY) { it + sourceId.toString() }) return@synchronized false
                val parsed = readRawCache(preferenceStore)
                var changed = false
                val updated = parsed.toMutableMap()
                for ((key, entry) in parsed) {
                    // KMK -->
                    if (entry.review?.candidate?.sourceId == sourceId) {
                        updated.remove(key)
                        changed = true
                        continue
                    }
                    // KMK <--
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
                                    coveredMissingChapters = nextAlt.coveredMissingChapters,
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
                    if (writeCacheEntries(updated, preferenceStore)) refreshAheadMapFromEntries(readCacheEntries(preferenceStore), preferenceStore)
                }
                // Suppress ignored-source badges even when disk persistence fails.
                _matchMap.value = _matchMap.value.filterValues { it.sourceId != sourceId }
                _aheadMap.value = _aheadMap.value.filterKeys { it in _matchMap.value }
                true
            }

        fun clearIgnoredSources(preferenceStore: PreferenceStore = Injekt.get()): Boolean =
            synchronized(cacheIoLock) {
                changeExclusions(preferenceStore, IGNORED_SOURCES_PREF_KEY) { emptySet() }
            }
        // KMK <--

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
            if (backup.version != 1 || backup.maxSources !in 1..30) return false
            // KMK -->
            searchSettingsChanged()
            // KMK <--
            var complete = true
            fun <T> commit(pref: tachiyomi.core.common.preference.Preference<T>, value: T) {
                if (pref !is tachiyomi.core.common.preference.AndroidPreference<T> || !pref.setCommitted(value)) {
                    complete = false
                }
            }
            if (backup.smartShelvesJson.isNotBlank()) {
                commit(preferenceStore.getString(TakimiBackupManager.SMART_SHELVES_JSON_PREF_KEY, ""), backup.smartShelvesJson)
            }
            commit(preferenceStore.getBoolean(AUTO_SCAN_PREF_KEY, true), backup.autoScan)
            commit(preferenceStore.getInt(MAX_SOURCES_PREF_KEY, RADAR_MAX_SOURCES), backup.maxSources)
            commit(preferenceStore.getBoolean(SAME_LANG_ONLY_PREF_KEY, true), backup.sameLangOnly)
            commit(preferenceStore.getBoolean(AUTO_AFTER_UPDATE_PREF_KEY, false), backup.autoAfterUpdate)
            commit(preferenceStore.getBoolean(NOTIFY_BATCH_PREF_KEY, true), backup.notifyBatch)
            commit(preferenceStore.getBoolean(SHOW_BADGE_PREF_KEY, true), backup.showBadge)
            commit(preferenceStore.getStringSet(IGNORED_MANGA_PREF_KEY, emptySet()), backup.ignoredMangaIds)
            if (backup.mangaNotes.isNotEmpty() && !MangaNotesStore.importMapChecked(backup.mangaNotes, preferenceStore)) complete = false
            if (backup.pinnedMangaIds.isNotEmpty() && !TakimiMetadataStore.importPinnedChecked(backup.pinnedMangaIds, preferenceStore)) complete = false
            if (backup.mangaRatings.isNotEmpty() && !TakimiMetadataStore.importRatingsChecked(backup.mangaRatings, preferenceStore)) complete = false
            if (backup.customRadarQueries.isNotEmpty() && !TakimiMetadataStore.importRadarQueriesChecked(backup.customRadarQueries, preferenceStore)) complete = false
            if (backup.priorityRadarSources.isNotBlank()) {
                commit(preferenceStore.getString(PRIORITY_SOURCES_PREF_KEY, ""), backup.priorityRadarSources)
            }
            if (backup.scanPresets.isNotEmpty() &&
                !eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.importPresetsChecked(backup.scanPresets, preferenceStore)
            ) {
                complete = false
            }
            if (backup.mangaAutoScrollSpeeds.isNotEmpty() &&
                !eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.importSpeedsChecked(backup.mangaAutoScrollSpeeds, preferenceStore)
            ) {
                complete = false
            }
            commit(preferenceStore.getStringSet(IGNORED_SOURCES_PREF_KEY, emptySet()), backup.ignoredSourceIds)
            return complete
        }

        @Synchronized
        fun startBatchScanForMangaIds(mangaIds: List<Long>) {
            if (mangaIds.isEmpty() || batchJob?.isCompleted == false) return
            val idSet = mangaIds.toSet()
            batchJob = batchScope.launch {
                val preferenceStore: PreferenceStore = Injekt.get()
                val sourcePreferences: SourcePreferences = Injekt.get()
                val sourceManager: SourceManager = Injekt.get()
                val getLibraryManga: GetLibraryManga = Injekt.get()

                val radar = SourceRadar(
                    preferenceStore = preferenceStore,
                    sourcePreferences = sourcePreferences,
                    sourceManager = sourceManager,
                )

                val candidates = runCatching { getLibraryManga.await() }
                    .onFailure {
                        if (it is CancellationException || it !is Exception) throw it
                        currentCoroutineContext().ensureActive()
                    }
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
                val timing = TakimiTimings.begin(TakimiTimings.Metric.RADAR_BATCH)
                var timingOutcome = "returned"
                try {
                    for ((index, libManga) in candidates.withIndex()) {
                        // KMK -->
                        val match = runCatching {
                            radar.scanIfNeeded(
                                manga = libManga.manga,
                                // KMK <--
                                force = true,
                            )
                        }.onFailure {
                            if (it is CancellationException || it !is Exception) throw it
                            currentCoroutineContext().ensureActive()
                        }.getOrNull()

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
                } catch (e: CancellationException) {
                    timingOutcome = "cancelled"
                    throw e
                } catch (e: Throwable) {
                    timingOutcome = "threw"
                    throw e
                } finally {
                    val state = _batchState.value
                    if (timingOutcome == "returned" && state.processed < state.total) timingOutcome = "partial"
                    TakimiTimings.finish(timing, timingOutcome, units = state.processed)
                    _batchState.value = state.copy(isRunning = false)
                }
            }
        }

        private fun showBatchNotification(foundLines: List<String>) {
            if (foundLines.isEmpty()) return
            runCatching {
                val app = Injekt.get<Application>()
                if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return@runCatching
                }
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

        @Synchronized
        fun stopBatchScan() {
            batchJob?.cancel()
        }

        @Synchronized
        fun startBatchScan(automatic: Boolean = false): Boolean {
            if (batchJob?.isCompleted == false) return false
            batchJob = batchScope.launch {
                val preferenceStore: PreferenceStore = Injekt.get()
                if (automatic && (
                        !preferenceStore.getBoolean(AUTO_SCAN_PREF_KEY, true).get() ||
                            !preferenceStore.getBoolean(AUTO_AFTER_UPDATE_PREF_KEY, false).get()
                        )
                ) {
                    return@launch
                }
                val sourcePreferences: SourcePreferences = Injekt.get()
                val sourceManager: SourceManager = Injekt.get()
                val getLibraryManga: GetLibraryManga = Injekt.get()

                val radar = SourceRadar(
                    preferenceStore = preferenceStore,
                    sourcePreferences = sourcePreferences,
                    sourceManager = sourceManager,
                )

                val allowedCatIds = preferenceStore.getStringSet(BATCH_CATEGORY_IDS_PREF_KEY, emptySet()).get()
                    .mapNotNull { it.toLongOrNull() }
                    .toSet()

                val candidates = runCatching { getLibraryManga.await() }
                    .onFailure {
                        if (it is CancellationException || it !is Exception) throw it
                        currentCoroutineContext().ensureActive()
                    }
                    .getOrDefault(emptyList())
                    .distinctBy { it.manga.id }
                    .filter { libManga ->
                        val inAllowedCategory = allowedCatIds.isEmpty() ||
                            libManga.categories.any { it in allowedCatIds } ||
                            (0L in allowedCatIds && libManga.categories.isEmpty())
                        inAllowedCategory &&
                            libManga.manga.source != 0L &&
                            libManga.manga.source != MERGED_SOURCE_ID &&
                            !radar.isMangaIgnored(libManga.manga.id)
                    }

                _batchState.value = RadarBatchState(
                    isRunning = true,
                    processed = 0,
                    total = candidates.size,
                    foundAhead = 0,
                )

                var foundCount = 0
                val foundLines = mutableListOf<String>()
                val timing = TakimiTimings.begin(TakimiTimings.Metric.RADAR_BATCH)
                var timingOutcome = "returned"
                try {
                    for ((index, libManga) in candidates.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        if (automatic && (
                                !radar.isAutoScanEnabled() ||
                                    !preferenceStore.getBoolean(AUTO_AFTER_UPDATE_PREF_KEY, false).get()
                                )
                        ) {
                            break
                        }
                        // KMK -->
                        val match = runCatching {
                            radar.scanIfNeeded(
                                manga = libManga.manga,
                                // KMK <--
                                force = false,
                                automatic = automatic,
                            )
                        }.onFailure {
                            if (it is CancellationException || it !is Exception) throw it
                            currentCoroutineContext().ensureActive()
                        }.getOrNull()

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
                } catch (e: CancellationException) {
                    timingOutcome = "cancelled"
                    throw e
                } catch (e: Throwable) {
                    timingOutcome = "threw"
                    throw e
                } finally {
                    val state = _batchState.value
                    if (timingOutcome == "returned" && state.processed < state.total) timingOutcome = "partial"
                    TakimiTimings.finish(timing, timingOutcome, units = state.processed)
                    _batchState.value = state.copy(isRunning = false)
                }
            }
            return true
        }
    }
}
