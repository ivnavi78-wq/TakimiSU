package eu.kanade.presentation.more.stats.data

sealed interface StatsData {

    data class Overview(
        val libraryMangaCount: Int,
        val completedMangaCount: Int,
        val totalReadDuration: Long,
    ) : StatsData

    data class Titles(
        val globalUpdateItemCount: Int,
        val startedMangaCount: Int,
        val localMangaCount: Int,
    ) : StatsData

    data class Chapters(
        val totalChapterCount: Int,
        val readChapterCount: Int,
        val downloadCount: Int,
    ) : StatsData

    data class Trackers(
        val trackedTitleCount: Int,
        val meanScore: Double,
        val trackerCount: Int,
    ) : StatsData

    // TakimiSU -->
    data class RatedGenreItem(
        val genre: String,
        val avgRating: Double,
        val ratedCount: Int,
    )

    data class SourceHealthItem(
        val sourceId: Long,
        val sourceName: String,
        val mangaCount: Int,
        val readChapters: Int,
        val radarAheadCount: Int,
        val inCooldown: Boolean,
        val consecutiveFailures: Int,
        val lastReason: String,
        val healthScore: Int,
    )

    data class TakimiAnalytics(
        val currentStreakDays: Int,
        val longestStreakDays: Int,
        val chaptersLast7Days: Int,
        val chaptersLast30Days: Int,
        val unreadChaptersBacklog: Int,
        val estimatedBacklogHours: Double,
        val topGenres: List<Pair<String, Int>>,
        val topSources: List<Pair<String, Int>>,
        val readDurationLast7DaysMs: Long = 0L,
        val readDurationLast30DaysMs: Long = 0L,
        val heatmapDays: List<Int> = emptyList(),
        val topRatedGenres: List<RatedGenreItem> = emptyList(),
        val topScanlators: List<Pair<String, Int>> = emptyList(),
        val sourceHealth: List<SourceHealthItem> = emptyList(),
        val scanlatorsFromPins: Boolean = false,
    ) : StatsData
    // TakimiSU <--
}
