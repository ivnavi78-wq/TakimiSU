package eu.kanade.presentation.more.stats.data

import eu.kanade.tachiyomi.ui.manga.SourceHealthEntry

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
        val inCooldown: Boolean = false,
        val consecutiveFailures: Int = 0,
        val lastReason: String = "",
        val healthScore: Int = 100,
    ) {
        fun withHealth(health: SourceHealthEntry?, now: Long): SourceHealthItem {
            val paused = health?.isInCooldown(now) == true
            val failures = (health?.consecutiveFailures ?: 0).coerceAtLeast(0)
            val aheadRatio = radarAheadCount.toDouble() / mangaCount.coerceAtLeast(1).toDouble()
            val score = (100 - (if (paused) 45 else 0) - failures.coerceAtMost(3) * 12 - (aheadRatio * 35.0).toInt())
                .coerceIn(0, 100)
            return copy(
                inCooldown = paused,
                consecutiveFailures = failures,
                lastReason = health?.lastReason.orEmpty(),
                healthScore = score,
            )
        }
    }

    data class ReadingActivityBucket(val label: String, val durationMs: Long)

    data class ReadingPeriod(
        val days: Int,
        val durationMs: Long,
        val chapterCount: Int,
        val titleCount: Int,
        val activity: List<ReadingActivityBucket>,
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
        val readingPeriods: List<ReadingPeriod> = emptyList(),
    ) : StatsData
    // TakimiSU <--
}
