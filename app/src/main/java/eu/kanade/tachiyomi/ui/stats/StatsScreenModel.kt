package eu.kanade.tachiyomi.ui.stats

import androidx.compose.ui.util.fastDistinctBy
import androidx.compose.ui.util.fastFilter
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.core.util.fastCountNot
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetReadMangaNotInLibraryView
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

class StatsScreenModel(
    private val downloadManager: DownloadManager = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val getTotalReadDuration: GetTotalReadDuration = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val preferences: LibraryPreferences = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    // TakimiSU -->
    private val getHistory: GetHistory = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    // TakimiSU <--
    // SY -->
    private val getReadMangaNotInLibraryView: GetReadMangaNotInLibraryView = Injekt.get(),
    // SY <--
) : StateScreenModel<StatsScreenState>(StatsScreenState.Loading) {

    private val loggedInTrackers by lazy { trackerManager.loggedInTrackers() }

    // SY -->
    private val _allRead = MutableStateFlow(false)
    val allRead = _allRead.asStateFlow()
    // SY <--

    init {
        // SY -->
        _allRead.onEach { allRead ->
            TakimiTimings.measure(TakimiTimings.Metric.STATISTICS) {
                mutableState.update { StatsScreenState.Loading }
                val libraryManga = getLibraryManga.await() + if (allRead) {
                    getReadMangaNotInLibraryView.await()
                } else {
                    emptyList()
                }
                // SY <--

                val distinctLibraryManga = libraryManga.fastDistinctBy { it.id }

                val mangaTrackMap = getMangaTrackMap(distinctLibraryManga)
                val scoredMangaTrackerMap = getScoredMangaTrackMap(mangaTrackMap)

                val meanScore = getTrackMeanScore(scoredMangaTrackerMap)

                val overviewStatData = StatsData.Overview(
                    libraryMangaCount = distinctLibraryManga.size,
                    completedMangaCount = distinctLibraryManga.count {
                        it.manga.status.toInt() == SManga.COMPLETED && it.unreadCount == 0L
                    },
                    totalReadDuration = getTotalReadDuration.await(),
                )

                val titlesStatData = StatsData.Titles(
                    globalUpdateItemCount = getGlobalUpdateItemCount(libraryManga),
                    startedMangaCount = distinctLibraryManga.count { it.hasStarted },
                    localMangaCount = distinctLibraryManga.count { it.manga.isLocal() },
                )

                val chaptersStatData = StatsData.Chapters(
                    totalChapterCount = distinctLibraryManga.sumOf { it.totalChapters }.toInt(),
                    readChapterCount = distinctLibraryManga.sumOf { it.readCount }.toInt(),
                    downloadCount = downloadManager.getDownloadCount(),
                )

                val trackersStatData = StatsData.Trackers(
                    trackedTitleCount = mangaTrackMap.count { it.value.isNotEmpty() },
                    meanScore = meanScore,
                    trackerCount = loggedInTrackers.size,
                )

                // TakimiSU -->
                val takimiAnalytics = TakimiTimings.measure(TakimiTimings.Metric.STATS_ANALYTICS, distinctLibraryManga.size) {
                    computeTakimiAnalytics(libraryManga = distinctLibraryManga)
                }
                // TakimiSU <--

                mutableState.update {
                    StatsScreenState.Success(
                        overview = overviewStatData,
                        titles = titlesStatData,
                        chapters = chaptersStatData,
                        trackers = trackersStatData,
                        // TakimiSU -->
                        takimiAnalytics = takimiAnalytics,
                        // TakimiSU <--
                    )
                }
                // SY -->
            }
        }.launchIn(screenModelScope)
        // SY <--
    }

    private fun getGlobalUpdateItemCount(libraryManga: List<LibraryManga>): Int {
        val includedCategories = preferences.updateCategories().get().map { it.toLong() }.toSet()
        val excludedCategories = preferences.updateCategoriesExclude().get().map { it.toLong() }.toSet()
        val updateRestrictions = preferences.autoUpdateMangaRestrictions().get()

        return libraryManga.filter {
            val included = includedCategories.isEmpty() || it.categories.intersect(includedCategories).isNotEmpty()
            val excluded = it.categories.intersect(excludedCategories).isNotEmpty()
            included && !excluded
        }
            .fastCountNot {
                (MANGA_NON_COMPLETED in updateRestrictions && it.manga.status.toInt() == SManga.COMPLETED) ||
                    (MANGA_HAS_UNREAD in updateRestrictions && it.unreadCount != 0L) ||
                    (MANGA_NON_READ in updateRestrictions && it.totalChapters > 0 && !it.hasStarted)
            }
    }

    private suspend fun getMangaTrackMap(libraryManga: List<LibraryManga>): Map<Long, List<Track>> {
        val loggedInTrackerIds = loggedInTrackers.map { it.id }.toHashSet()
        if (loggedInTrackerIds.isEmpty()) return emptyMap()
        return buildMap {
            for (ids in libraryManga.map { it.id }.chunked(400)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                getTracks.await(ids).forEach { (id, tracks) ->
                    val loggedIn = tracks.fastFilter { it.trackerId in loggedInTrackerIds }
                    if (loggedIn.isNotEmpty()) put(id, loggedIn)
                }
            }
        }
    }

    private fun getScoredMangaTrackMap(mangaTrackMap: Map<Long, List<Track>>): Map<Long, List<Track>> {
        return mangaTrackMap.mapNotNull { (mangaId, tracks) ->
            val trackList = tracks.mapNotNull { track ->
                track.takeIf { it.score > 0.0 }
            }
            if (trackList.isEmpty()) return@mapNotNull null
            mangaId to trackList
        }.toMap()
    }

    private fun getTrackMeanScore(scoredMangaTrackMap: Map<Long, List<Track>>): Double {
        return scoredMangaTrackMap
            .map { (_, tracks) ->
                tracks.map(::get10PointScore).average()
            }
            .fastFilter { !it.isNaN() }
            .average()
    }

    private fun get10PointScore(track: Track): Double {
        val service = trackerManager.get(track.trackerId)!!
        return service.get10PointScore(track)
    }

    fun toggleReadManga() {
        _allRead.value = !_allRead.value
    }

    // TakimiSU -->
    private suspend fun computeTakimiAnalytics(
        libraryManga: List<LibraryManga>,
    ): StatsData.TakimiAnalytics = withIOContext {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val todayDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val todayDay = todayDate.toEpochDay()

        val day7Cutoff = todayDate.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val day30Cutoff = todayDate.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
        val yearStart = todayDate.withDayOfMonth(1).minusMonths(11)
        val yearCutoff = yearStart.atStartOfDay(zone).toInstant().toEpochMilli()

        val heatmapStart = todayDate
            .minusWeeks(11)
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val heatmapStartDay = heatmapStart.toEpochDay()
        val activeDays = HashSet<Long>()
        val dailyChapters = HashMap<Long, MutableSet<Long>>()
        val chapters7Ids = HashSet<Long>()
        val chapters30Ids = HashSet<Long>()
        val chaptersYearIds = HashSet<Long>()
        val dailyDuration = HashMap<LocalDate, Long>()
        var duration7Ms = 0L
        var duration30Ms = 0L
        var scopedDurationMs = 0.0
        val scopedChapterIds = HashSet<Long>()

        val libraryIds = libraryManga.map { it.id }.toSet()
        val donorIds = TakimiChapterBridgeStore.linksByPrimary.value.values
            .filter { it.primaryMangaId in libraryIds }
            .map { it.bridgeMangaId }
        val sessions = Injekt.get<tachiyomi.domain.history.repository.HistoryRepository>()
            .getAllReadingSessions()
        for (session in sessions) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val end = session.readAt.time
            val duration = session.sessionReadDuration
            if (end !in 1L..now || duration !in 1L..minOf(end, 7L * 86_400_000L)) continue
            val start = end - duration
            scopedDurationMs += duration.toDouble()
            scopedChapterIds += session.chapterId
            if (end > day7Cutoff) {
                chapters7Ids += session.chapterId
                duration7Ms += end - maxOf(start, day7Cutoff)
            }
            if (end > day30Cutoff) {
                chapters30Ids += session.chapterId
                duration30Ms += end - maxOf(start, day30Cutoff)
            }
            if (end > yearCutoff) chaptersYearIds += session.chapterId
            var cursor = start
            while (cursor < end) {
                val day = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
                val epochDay = day.toEpochDay()
                activeDays += epochDay
                if (epochDay >= heatmapStartDay) {
                    dailyChapters.getOrPut(epochDay) { HashSet() }.add(session.chapterId)
                }
                val next = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                if (next <= cursor) break
                val segmentEnd = minOf(end, next)
                if (!day.isBefore(yearStart)) {
                    dailyDuration[day] = (dailyDuration[day] ?: 0L) + segmentEnd - cursor
                }
                cursor = segmentEnd
            }
        }
        val chapters7 = chapters7Ids.size
        val chapters30 = chapters30Ids.size
        val scopedHistoryCount = scopedChapterIds.size

        val titleByChapter = HashMap<Long, Long>()
        val statsDb = Injekt.get<tachiyomi.data.DatabaseHandler>()
        for (chapterIds in chaptersYearIds.toList().chunked(400)) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val identities = statsDb.await {
                chaptersQueries.getReadingTitleIdsByChapterIds(chapterIds) { chapterId, mangaId ->
                    chapterId to mangaId
                }.executeAsList()
            }
            identities.forEach { (chapterId, mangaId) -> titleByChapter[chapterId] = mangaId }
        }
        fun period(days: Int, ids: Set<Long>, buckets: List<StatsData.ReadingActivityBucket>): StatsData.ReadingPeriod =
            StatsData.ReadingPeriod(
                days = days,
                durationMs = buckets.sumOf { it.durationMs },
                chapterCount = ids.size,
                titleCount = ids.mapNotNull { titleByChapter[it] }.distinct().size,
                activity = buckets,
            )
        val readingPeriods = listOf(
            period(7, chapters7Ids, readingActivityBuckets(todayDate.minusDays(6), todayDate, dailyDuration, 1)),
            period(30, chapters30Ids, readingActivityBuckets(todayDate.minusDays(29), todayDate, dailyDuration, 5)),
            period(365, chaptersYearIds, readingActivityBuckets(yearStart, todayDate, dailyDuration, null)),
        )

        // 12-недельная тепловая карта (Пн..Вс, 84 ячейки; будущие дни текущей недели = -1)
        val heatmapDays = List(84) { offset ->
            val day = heatmapStartDay + offset
            if (day > todayDay) -1 else (dailyChapters[day]?.size ?: 0)
        }

        var currentStreak = 0
        var cursor = when {
            todayDay in activeDays -> todayDay
            (todayDay - 1L) in activeDays -> todayDay - 1L
            else -> -1L
        }
        if (cursor >= 0L) {
            while (cursor in activeDays) {
                currentStreak++
                cursor--
            }
        }

        var longestStreak = 0
        if (activeDays.isNotEmpty()) {
            val sortedDays = activeDays.sorted()
            var run = 1
            longestStreak = 1
            for (i in 1 until sortedDays.size) {
                if (sortedDays[i] == sortedDays[i - 1] + 1L) {
                    run++
                    if (run > longestStreak) longestStreak = run
                } else {
                    run = 1
                }
            }
        }

        val unreadBacklog = libraryManga.sumOf { it.unreadCount }.toInt().coerceAtLeast(0)
        val avgMsPerChapter = if (scopedHistoryCount > 0) {
            (scopedDurationMs / scopedHistoryCount).coerceIn(90_000.0, 900_000.0)
        } else {
            210_000.0
        }
        val backlogHours = (unreadBacklog * avgMsPerChapter) / 3_600_000.0

        TakimiMetadataStore.ensureLoaded()
        val genreCanonical = HashMap<String, String>()
        val genreCounts = HashMap<String, Int>()
        val genreRatingSum = HashMap<String, Double>()
        val genreRatingCnt = HashMap<String, Int>()
        var totalRatedManga = 0

        for (lm in libraryManga) {
            val genres = lm.manga.genre.orEmpty()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }
                .map { raw -> genreCanonical.getOrPut(raw.lowercase()) { raw } }

            if (lm.hasStarted || lm.readCount > 0L) {
                genres.forEach { g ->
                    genreCounts[g] = (genreCounts[g] ?: 0) + 1
                }
            }

            val rating = TakimiMetadataStore.getRating(lm.manga.id)
            if (rating in 1..10) {
                totalRatedManga++
                genres.forEach { g ->
                    genreRatingSum[g] = (genreRatingSum[g] ?: 0.0) + rating.toDouble()
                    genreRatingCnt[g] = (genreRatingCnt[g] ?: 0) + 1
                }
            }
        }

        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        val minRatedThreshold = if (totalRatedManga >= 6) 2 else 1
        val topRatedGenres = genreRatingCnt.entries
            .filter { it.value >= minRatedThreshold }
            .map { (g, cnt) ->
                StatsData.RatedGenreItem(
                    genre = g,
                    avgRating = (genreRatingSum[g] ?: 0.0) / cnt.toDouble(),
                    ratedCount = cnt,
                )
            }
            .sortedWith(
                compareByDescending<StatsData.RatedGenreItem> { it.avgRating }
                    .thenByDescending { it.ratedCount },
            )
            .take(5)

        // Любимые команды переводчиков по прочитанным главам выбранных тайтлов и активных доноров.
        val scanlatorCanonical = HashMap<String, String>()
        val scanlatorCounts = HashMap<String, Int>()
        val scanlatorMangaIds = (libraryManga.filter { it.readCount > 0L }.map { it.id } + donorIds).distinct()
        TakimiTimings.measure(TakimiTimings.Metric.STATS_SCANLATORS, scanlatorMangaIds.size) {
            val db = Injekt.get<tachiyomi.data.DatabaseHandler>()
            for (ids in scanlatorMangaIds.chunked(400)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val counts = db.await {
                    chaptersQueries.getReadScanlatorCountsByMangaIds(ids) { scanlator, count ->
                        scanlator to count
                    }.executeAsList()
                }
                for ((scanlator, count) in counts) {
                    val rawSc = scanlator?.trim()?.takeIf { it.length >= 2 } ?: continue
                    val sc = scanlatorCanonical.getOrPut(rawSc.lowercase()) { rawSc }
                    scanlatorCounts[sc] = (scanlatorCounts[sc] ?: 0) + count.toInt()
                }
            }
        }
        val scanlatorsFromPins = scanlatorCounts.isEmpty()
        if (scanlatorsFromPins) {
            TakimiScanlatorPinStore.exportPins().filter { it.mangaId in libraryIds }.forEach { pin ->
                val rawSc = pin.scanlator.trim()
                if (rawSc.length >= 2) {
                    val sc = scanlatorCanonical.getOrPut(rawSc.lowercase()) { rawSc }
                    scanlatorCounts[sc] = (scanlatorCounts[sc] ?: 0) + 1
                }
            }
        }
        val topScanlators = scanlatorCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        // Топ источников и рейтинг здоровья (Радар + RadarSourceHealth)
        SourceRadar.ensureAheadMapLoaded()
        val radarMatches = SourceRadar.matchMap.value
        val healthMap = RadarSourceHealth.entries.value

        val sourceReadCounts = HashMap<String, Int>()
        val bySource = libraryManga.groupBy { it.manga.source }
        val sourceHealthList = ArrayList<StatsData.SourceHealthItem>()

        for ((sourceId, list) in bySource) {
            val name = sourceManager.getOrStub(sourceId).name.ifBlank { "Источник #$sourceId" }
            val readSum = list.sumOf { it.readCount }.toInt()
            if (readSum > 0) {
                sourceReadCounts[name] = (sourceReadCounts[name] ?: 0) + readSum
            }
            if (list.first().manga.isLocal() || sourceId == 6969L) continue

            val aheadCnt = list.count { (radarMatches[it.manga.id]?.aheadBy ?: 0) > 0 }
            sourceHealthList.add(
                StatsData.SourceHealthItem(
                    sourceId = sourceId,
                    sourceName = name,
                    mangaCount = list.size,
                    readChapters = readSum,
                    radarAheadCount = aheadCnt,
                ).withHealth(healthMap[sourceId], now),
            )
        }

        val topSources = sourceReadCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        StatsData.TakimiAnalytics(
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            chaptersLast7Days = chapters7,
            chaptersLast30Days = chapters30,
            unreadChaptersBacklog = unreadBacklog,
            estimatedBacklogHours = backlogHours,
            topGenres = topGenres,
            topSources = topSources,
            readDurationLast7DaysMs = duration7Ms,
            readDurationLast30DaysMs = duration30Ms,
            heatmapDays = heatmapDays,
            topRatedGenres = topRatedGenres,
            topScanlators = topScanlators,
            scanlatorsFromPins = scanlatorsFromPins,
            sourceHealth = sourceHealthList,
            readingPeriods = readingPeriods,
        )
    }
    // TakimiSU <--
}

/** Local calendar buckets; the current month/day may be partial. Zero activity is retained. */
internal fun readingActivityBuckets(
    start: LocalDate,
    end: LocalDate,
    dailyDuration: Map<LocalDate, Long>,
    stepDays: Int?,
): List<StatsData.ReadingActivityBucket> = buildList {
    val dateFormat = DateTimeFormatter.ofPattern(if (stepDays == null) "LLL" else "dd.MM")
    var first = start
    while (!first.isAfter(end)) {
        val next = if (stepDays == null) first.plusMonths(1) else first.plusDays(stepDays.toLong())
        val last = minOf(end, next.minusDays(1))
        var date = first
        var duration = 0L
        while (!date.isAfter(last)) {
            duration += dailyDuration[date] ?: 0L
            date = date.plusDays(1)
        }
        add(StatsData.ReadingActivityBucket(first.format(dateFormat), duration))
        first = next
    }
}
