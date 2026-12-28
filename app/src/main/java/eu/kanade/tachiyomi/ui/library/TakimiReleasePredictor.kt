package eu.kanade.tachiyomi.ui.library

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.LogPrivacy
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

enum class ReleaseStability(val label: String) {
    HIGH("Стабильно"),
    MEDIUM("Обычно"),
    IRREGULAR("Плавающий"),
}

enum class ReleaseBucket {
    DUE_OR_TODAY,
    SOON_7_DAYS,
    OVERDUE,
    LATER,
}

data class MangaReleasePrediction(
    val mangaId: Long,
    val title: String,
    val sourceId: Long,
    val sourceName: String,
    val medianCycleDays: Double,
    val stability: ReleaseStability,
    val typicalDayOfWeek: DayOfWeek?,
    val lastReleaseMs: Long,
    val predictedNextMs: Long,
    val daysUntilNext: Double,
    val overdueRatio: Double,
    val bucket: ReleaseBucket,
    val unreadCount: Int,
    val sampleCount: Int,
)

@Serializable
private data class CachedPredictionWindow(
    val mangaId: Long,
    val medianCycleDays: Double,
    val predictedNextMs: Long,
    val computedAtMs: Long,
    val stableEnoughToDefer: Boolean = false,
    val identity: String? = null,
    val zoneId: String? = null,
    val observedLastUpdateMs: Long? = null,
    // KMK -->
    val chapters: ReleaseChapterSnapshot? = null,
    // KMK <--
)

// KMK --> Restore or filter changes may keep both the URL and lastUpdate unchanged.
@Serializable
internal data class ReleaseChapterSnapshot(
    val total: Long,
    val lastUpload: Long,
    val lastFetch: Long,
    val flags: Long,
) {
    constructor(row: LibraryManga) : this(row.totalChapters, row.latestUpload, row.chapterFetchedAt, row.chapterFlags)
}
// KMK <--

@Serializable
private data class ReleasePredictorCacheFile(
    val updatedAtMs: Long = 0L,
    val entries: List<CachedPredictionWindow> = emptyList(),
)

// Local cache identity only; never use this fingerprint as a diagnostic identifier.
internal fun releasePredictionIdentity(sourceId: Long, url: String): String? {
    if (url.isBlank()) return null
    val bytes = "$sourceId:$url".toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}

object TakimiReleasePredictor {
    private const val FILE_NAME = "takimisu_release_predictor_cache.json"
    private const val DAY_MS = 86_400_000L
    private const val SMART_WINDOW_LEAD_MS = 18L * 3_600_000L
    private const val CACHE_REFRESH_INTERVAL_MS = 12L * 3_600_000L
    private const val MAX_CACHE_AGE_MS = 14L * DAY_MS

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private var cacheGeneration = 0L
    private val refreshMutex = Mutex()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    @Volatile
    private var lastCacheUpdatedAtMs: Long = 0L

    @Volatile
    private var cacheZoneId: String? = null

    @Volatile
    private var cachedWindows: Map<Long, CachedPredictionWindow> = emptyMap()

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

    fun formatDayOfWeekShort(dow: DayOfWeek?): String = when (dow) {
        DayOfWeek.MONDAY -> "Пн"
        DayOfWeek.TUESDAY -> "Вт"
        DayOfWeek.WEDNESDAY -> "Ср"
        DayOfWeek.THURSDAY -> "Чт"
        DayOfWeek.FRIDAY -> "Пт"
        DayOfWeek.SATURDAY -> "Сб"
        DayOfWeek.SUNDAY -> "Вс"
        null -> ""
    }

    internal fun computeForReleaseDates(
        mangaId: Long,
        title: String,
        sourceId: Long,
        sourceName: String,
        unreadCount: Int,
        releaseDates: List<Long>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): MangaReleasePrediction? {
        if (releaseDates.size < 3) return null

        // Берём реальные даты публикации (не из будущего), дедуплицируем пачки в один релизный день
        val latestByDay = mutableMapOf<LocalDate, Long>()
        for (rawTs in releaseDates) {
            val ts = if (rawTs in 1L..9_999_999_999L) rawTs * 1000L else rawTs
            if (ts !in 1L..nowMs) continue
            val date = Instant.ofEpochMilli(ts).atZone(zoneId).toLocalDate()
            latestByDay[date] = maxOf(latestByDay[date] ?: ts, ts)
        }
        val releaseTimestamps = latestByDay.values.sorted()

        if (releaseTimestamps.size < 3) return null
        val recent = if (releaseTimestamps.size > 15) {
            releaseTimestamps.subList(releaseTimestamps.size - 15, releaseTimestamps.size)
        } else {
            releaseTimestamps
        }

        val allGaps = ArrayList<Double>(recent.size - 1)
        for (i in 1 until recent.size) {
            val gapDays = (recent[i] - recent[i - 1]).toDouble() / DAY_MS.toDouble()
            if (gapDays >= 0.5) {
                allGaps.add(gapDays)
            }
        }
        if (allGaps.size < 2) return null

        // Отсекаем межсезонные хиатусы > 180 дней, если остаётся минимум 2 рабочих интервала
        val filteredGaps = allGaps.filter { it <= 180.0 }.let { if (it.size >= 2) it else allGaps }
        val medianCycle = median(filteredGaps).coerceIn(1.0, 120.0)

        val deviations = filteredGaps.map { abs(it - medianCycle) }
        val mad = median(deviations)
        val relSpread = mad / medianCycle.coerceAtLeast(1.0)
        val stability = when {
            relSpread <= 0.25 && filteredGaps.size >= 4 &&
                allGaps.takeLast(4).all { abs(it - medianCycle) <= medianCycle * 0.5 } -> ReleaseStability.HIGH
            relSpread <= 0.55 -> ReleaseStability.MEDIUM
            else -> ReleaseStability.IRREGULAR
        }

        // Типичный день недели, если он повторяется минимум в 40% последних релизов
        val dowWindow = recent.takeLast(10)
        val dowCounts = dowWindow.groupingBy {
            Instant.ofEpochMilli(it).atZone(zoneId).dayOfWeek
        }.eachCount()
        val topDowEntry = dowCounts.maxByOrNull { it.value }
        val typicalDow = if (topDowEntry != null && topDowEntry.value.toDouble() / dowWindow.size.toDouble() >= 0.40) {
            topDowEntry.key
        } else {
            null
        }

        val lastReleaseMs = recent.last()
        val cycleMs = (medianCycle * DAY_MS.toDouble()).toLong().coerceAtLeast(DAY_MS)
        val predictedNextMs = lastReleaseMs + cycleMs
        val daysUntil = (predictedNextMs - nowMs).toDouble() / DAY_MS.toDouble()
        val elapsedMs = (nowMs - lastReleaseMs).coerceAtLeast(0L)
        val overdueRatio = elapsedMs.toDouble() / cycleMs.toDouble()

        val todayEndMs = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val bucket = when {
            overdueRatio >= 2.5 && elapsedMs >= 14L * DAY_MS -> ReleaseBucket.OVERDUE
            predictedNextMs < todayEndMs -> ReleaseBucket.DUE_OR_TODAY
            daysUntil <= 7.0 -> ReleaseBucket.SOON_7_DAYS
            else -> ReleaseBucket.LATER
        }

        return MangaReleasePrediction(
            mangaId = mangaId,
            title = title,
            sourceId = sourceId,
            sourceName = sourceName,
            medianCycleDays = medianCycle,
            stability = stability,
            typicalDayOfWeek = typicalDow,
            lastReleaseMs = lastReleaseMs,
            predictedNextMs = predictedNextMs,
            daysUntilNext = daysUntil,
            overdueRatio = overdueRatio,
            bucket = bucket,
            unreadCount = unreadCount,
            sampleCount = recent.size,
        )
    }

    suspend fun computeAllOngoingPredictions(): List<MangaReleasePrediction> = refreshMutex.withLock {
        computePredictionsLocked()
    }

    private suspend fun computePredictionsLocked(): List<MangaReleasePrediction> = withIOContext {
        val generation = synchronized(lock) { ++cacheGeneration }
        val library = Injekt.get<GetLibraryManga>().await()
        val chapters = Injekt.get<ChapterRepository>()
        val sourceManager = Injekt.get<SourceManager>()
        val nowMs = System.currentTimeMillis()
        val zoneId = ZoneId.systemDefault()

        val ongoing = library
            .distinctBy { it.manga.id }
            .filter { lm ->
                val m = lm.manga
                m.status.toInt() == SManga.ONGOING &&
                    !m.isLocal() &&
                    m.source != 6969L &&
                    lm.totalChapters >= 3L
            }

        // KMK --> Bound SQL parameters and release each batch before reading the next.
        val results = ongoing.chunked(64).flatMap { batch ->
            val releaseDates = chapters.getReleaseDatesByMangaIds(batch.map { it.manga.id })
            batch.mapNotNull { lm ->
                val manga = lm.manga
                computeForReleaseDates(
                    mangaId = manga.id,
                    title = manga.title,
                    sourceId = manga.source,
                    sourceName = sourceManager.getOrStub(manga.source).name.ifBlank { "#${manga.source}" },
                    unreadCount = lm.unreadCount.toInt(),
                    releaseDates = releaseDates[manga.id].orEmpty(),
                    nowMs = nowMs,
                    zoneId = zoneId,
                )
            }
        }
        // KMK <--

        val owners = ongoing.associateBy { it.manga.id }
        val cacheEntries = results.mapNotNull { pred ->
            // KMK -->
            val owner = owners[pred.mangaId] ?: return@mapNotNull null
            val manga = owner.manga
            // KMK <--
            val identity = releasePredictionIdentity(manga.source, manga.url) ?: return@mapNotNull null
            CachedPredictionWindow(
                mangaId = pred.mangaId,
                medianCycleDays = pred.medianCycleDays,
                predictedNextMs = pred.predictedNextMs,
                computedAtMs = nowMs,
                stableEnoughToDefer = pred.stability == ReleaseStability.HIGH && pred.sampleCount >= 5,
                identity = identity,
                zoneId = zoneId.id,
                observedLastUpdateMs = manga.lastUpdate,
                // KMK -->
                chapters = ReleaseChapterSnapshot(owner),
                // KMK <--
            )
        }

        synchronized(lock) {
            if (generation == cacheGeneration) {
                cachedWindows = cacheEntries.associateBy { it.mangaId }
                lastCacheUpdatedAtMs = nowMs
                cacheZoneId = zoneId.id
                saveToDiskLocked(nowMs, cacheEntries)
            }
        }

        results.sortedWith(
            compareBy<MangaReleasePrediction> { it.bucket.ordinal }
                .thenBy { it.daysUntilNext },
        )
    }

    fun invalidateCache() {
        synchronized(lock) {
            cacheGeneration++
            lastCacheUpdatedAtMs = 0L
            cachedWindows = emptyMap()
            saveToDiskLocked(0L, emptyList())
        }
    }

    fun invalidateManga(mangaId: Long) {
        if (mangaId <= 0L) return
        synchronized(lock) {
            cacheGeneration++
            cachedWindows = cachedWindows - mangaId
            lastCacheUpdatedAtMs = 0L
            saveToDiskLocked(0L, cachedWindows.values.toList())
        }
    }

    suspend fun refreshCacheIfStale(force: Boolean = false) = refreshMutex.withLock {
        val nowMs = System.currentTimeMillis()
        if (!force && cacheZoneId == ZoneId.systemDefault().id && lastCacheUpdatedAtMs > 0L &&
            (nowMs - lastCacheUpdatedAtMs) in 0 until CACHE_REFRESH_INTERVAL_MS
        ) {
            return@withLock
        }
        runCatching { computePredictionsLocked() }
            .onFailure {
                if (it is CancellationException) throw it
                // KMK -->
                Log.w("TakimiReleasePredictor", "Cannot refresh prediction cache [${LogPrivacy.failure(it)}]")
                // KMK <--
            }
        Unit
    }

    fun isDueSoon(
        mangaId: Long,
        nowMs: Long = System.currentTimeMillis(),
        sourceId: Long? = null,
        url: String? = null,
        // KMK -->
        current: LibraryManga? = null,
        // KMK <--
    ): Boolean {
        val entry = matchingWindow(mangaId, sourceId, url, current) ?: return false
        if (nowMs - entry.computedAtMs !in 0..MAX_CACHE_AGE_MS) return false
        return entry.predictedNextMs <= nowMs + DAY_MS
    }

    /**
     * Возвращает true, если в режиме «Умное окно обновления» этот онгоинг можно безопасно пропустить
     * до приближения его расчётного окна выхода главы.
     */
    fun shouldDeferInSmartWindow(
        mangaId: Long,
        isOngoing: Boolean,
        lastUpdateMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        sourceId: Long? = null,
        url: String? = null,
        // KMK -->
        current: LibraryManga? = null,
        // KMK <--
    ): Boolean {
        if (!isOngoing) return false
        val entry = matchingWindow(mangaId, sourceId, url, current) ?: return false
        if (entry.observedLastUpdateMs != lastUpdateMs) return false
        if (nowMs - entry.computedAtMs !in 0..MAX_CACHE_AGE_MS) return false
        if (!entry.stableEnoughToDefer || !entry.medianCycleDays.isFinite() || entry.medianCycleDays < 2.0) return false
        if (entry.predictedNextMs <= entry.computedAtMs ||
            entry.predictedNextMs - entry.computedAtMs > 120L * DAY_MS
        ) {
            return false
        }
        // Адаптивная страховка: пропорционально циклу (14..45 дн.), чтобы не ломать ежемесячные тайтлы
        val staleCheckLimitMs = ((entry.medianCycleDays * 1.15).coerceIn(14.0, 45.0) * DAY_MS.toDouble()).toLong()
        if (lastUpdateMs <= 0L || (nowMs - lastUpdateMs) !in 0 until staleCheckLimitMs) return false
        // Если расчётный выход дальше чем через 18 часов — откладываем
        // Never defer a release predicted for the current local calendar day.
        val todayEndMs = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
            .toLocalDate().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return entry.predictedNextMs > maxOf(nowMs + SMART_WINDOW_LEAD_MS, todayEndMs - 1)
    }

    private fun matchingWindow(mangaId: Long, sourceId: Long?, url: String?, current: LibraryManga?): CachedPredictionWindow? {
        if (sourceId == null || url == null) return null
        val entry = cachedWindows[mangaId] ?: return null
        val identity = releasePredictionIdentity(sourceId, url) ?: return null
        // KMK --> A stale forecast must never remove a title from this run.
        if (entry.identity != identity || entry.zoneId != ZoneId.systemDefault().id) return null
        if (current != null && (entry.chapters != ReleaseChapterSnapshot(current) || entry.observedLastUpdateMs != current.manga.lastUpdate)) {
            synchronized(lock) {
                if (cachedWindows[mangaId] === entry) lastCacheUpdatedAtMs = 0L
            }
            return null
        }
        return entry
        // KMK <--
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 7.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    private fun loadFromDiskLocked() {
        loaded = true
        val file = storageFile ?: return
        if (!file.exists() && !File(file.path + ".bak").exists()) return
        val parsed = runCatching {
            json.decodeFromString<ReleasePredictorCacheFile>(AtomicFile(file).readFully().toString(Charsets.UTF_8))
        }.onFailure { Log.w("TakimiReleasePredictor", "Cannot load prediction cache") }.getOrNull() ?: return
        if (parsed.entries.distinctBy { it.mangaId }.size != parsed.entries.size) return
        val validEntries = parsed.entries.filter {
            !it.identity.isNullOrBlank() && it.zoneId == ZoneId.systemDefault().id && it.observedLastUpdateMs != null
        }
        lastCacheUpdatedAtMs = if (validEntries.size == parsed.entries.size) parsed.updatedAtMs else 0L
        cachedWindows = validEntries.associateBy { it.mangaId }
        cacheZoneId = ZoneId.systemDefault().id
    }

    private fun saveToDiskLocked(updatedAtMs: Long, entries: List<CachedPredictionWindow>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(
                ReleasePredictorCacheFile(
                    updatedAtMs = updatedAtMs,
                    entries = entries,
                ),
            )
            val atomic = AtomicFile(file)
            // KMK -->
            atomic.writeVerified(payload.toByteArray(Charsets.UTF_8))
            // KMK <--
        }.onFailure {
            // A disposable forecast must not reappear after failed invalidation and restart.
            lastCacheUpdatedAtMs = 0L
            AtomicFile(file).delete()
            Log.w("TakimiReleasePredictor", "Cannot save prediction cache")
        }
    }
}
