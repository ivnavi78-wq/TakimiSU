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
    data class TakimiAnalytics(
        val currentStreakDays: Int,
        val longestStreakDays: Int,
        val chaptersLast7Days: Int,
        val chaptersLast30Days: Int,
        val unreadChaptersBacklog: Int,
        val estimatedBacklogHours: Double,
        val topGenres: List<Pair<String, Int>>,
        val topSources: List<Pair<String, Int>>,
    ) : StatsData
    // TakimiSU <--
}
