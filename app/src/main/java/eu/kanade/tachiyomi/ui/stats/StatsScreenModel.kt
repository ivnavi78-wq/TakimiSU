package eu.kanade.tachiyomi.ui.stats

import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.history.interactor.GetHistory
import java.util.TimeZone
import java.util.concurrent.TimeUnit

import androidx.compose.ui.util.fastDistinctBy
import androidx.compose.ui.util.fastFilter
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.core.util.fastCountNot
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetReadMangaNotInLibraryView
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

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
            val takimiAnalytics = computeTakimiAnalytics(
                libraryManga = distinctLibraryManga,
                totalReadDuration = overviewStatData.totalReadDuration,
                totalReadChapters = chaptersStatData.readChapterCount,
            )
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
        return libraryManga.associate { manga ->
            val tracks = getTracks.await(manga.id)
                .fastFilter { it.trackerId in loggedInTrackerIds }

            manga.id to tracks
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
        totalReadDuration: Long,
        totalReadChapters: Int,
    ): StatsData.TakimiAnalytics {
        val now = System.currentTimeMillis()
        val tz = TimeZone.getDefault()
        fun toLocalDay(ms: Long): Long = TimeUnit.MILLISECONDS.toDays(ms + tz.getOffset(ms))

        val day7Cutoff = now - 7L * 86_400_000L
        val day30Cutoff = now - 30L * 86_400_000L

        val activeDays = HashSet<Long>()
        var chapters7 = 0
        var chapters30 = 0

        for (lm in libraryManga) {
            if (!lm.hasStarted && lm.lastRead <= 0L) continue
            val historyList = runCatching { getHistory.await(lm.id) }.getOrDefault(emptyList())
            for (h in historyList) {
                val ts = h.readAt?.time ?: continue
                if (ts <= 0L) continue
                activeDays.add(toLocalDay(ts))
                if (ts >= day7Cutoff) chapters7++
                if (ts >= day30Cutoff) chapters30++
            }
        }

        val todayDay = toLocalDay(now)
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
        val avgMsPerChapter = if (totalReadChapters > 0 && totalReadDuration > 0L) {
            (totalReadDuration.toDouble() / totalReadChapters.toDouble()).coerceIn(90_000.0, 900_000.0)
        } else {
            210_000.0
        }
        val backlogHours = (unreadBacklog * avgMsPerChapter) / 3_600_000.0

        val genreCounts = HashMap<String, Int>()
        for (lm in libraryManga) {
            if (!lm.hasStarted && lm.readCount <= 0L) continue
            lm.manga.genre.orEmpty()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }
                .forEach { g ->
                    genreCounts[g] = (genreCounts[g] ?: 0) + 1
                }
        }
        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        val sourceReadCounts = HashMap<String, Int>()
        for (lm in libraryManga) {
            val weight = lm.readCount.toInt()
            if (weight <= 0) continue
            val name = sourceManager.getOrStub(lm.manga.source).name.ifBlank { "Источник #${lm.manga.source}" }
            sourceReadCounts[name] = (sourceReadCounts[name] ?: 0) + weight
        }
        val topSources = sourceReadCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        return StatsData.TakimiAnalytics(
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            chaptersLast7Days = chapters7,
            chaptersLast30Days = chapters30,
            unreadChaptersBacklog = unreadBacklog,
            estimatedBacklogHours = backlogHours,
            topGenres = topGenres,
            topSources = topSources,
        )
    }
    // TakimiSU <--
}
