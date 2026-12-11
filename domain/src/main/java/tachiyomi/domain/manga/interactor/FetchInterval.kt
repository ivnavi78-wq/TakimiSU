package tachiyomi.domain.manga.interactor

import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.TreeSet
import kotlin.math.absoluteValue

class FetchInterval(
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    suspend fun toMangaUpdate(
        manga: Manga,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
        // KMK -->
        latestRelease: Long? = null,
        // KMK <--
    ): MangaUpdate {
        val interval = manga.fetchInterval.takeIf { it < 0 } ?: calculateInterval(
            chapters = getChaptersByMangaId.awaitStrict(manga.id, applyFilter = true),
            zone = dateTime.zone,
            nowMillis = dateTime.toInstant().toEpochMilli(),
        )
        val currentWindow = if (window.first == 0L && window.second == 0L) {
            getWindow(dateTime)
        } else {
            window
        }
        // KMK -->
        val nextUpdate = calculateNextUpdate(manga, interval, dateTime, currentWindow, latestRelease)
        // KMK <--

        return MangaUpdate(id = manga.id, nextUpdate = nextUpdate, fetchInterval = interval)
    }

    fun getWindow(dateTime: ZonedDateTime): Pair<Long, Long> {
        val today = dateTime.toLocalDate().atStartOfDay(dateTime.zone)
        val lowerBound = today.minusDays(GRACE_PERIOD)
        val upperBound = today.plusDays(GRACE_PERIOD)
        return Pair(lowerBound.toEpochSecond() * 1000, upperBound.toEpochSecond() * 1000 - 1)
    }

    internal fun calculateInterval(
        chapters: List<Chapter>,
        zone: ZoneId,
        nowMillis: Long = System.currentTimeMillis(),
    ): Int {
        val chapterWindow = if (chapters.size <= 8) 3 else 10

        // KMK --> Only the latest distinct release days affect the median.
        fun recentDates(timestamp: (Chapter) -> Long): List<LocalDate> {
            val recent = TreeSet<LocalDate>()
            var oldestRetainedMidnight = 1L
            for (chapter in chapters) {
                val millis = timestamp(chapter)
                if (millis !in oldestRetainedMidnight..nowMillis) continue
                val day = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
                if (recent.add(day) && recent.size >= chapterWindow) {
                    if (recent.size > chapterWindow) recent.pollFirst()
                    oldestRetainedMidnight = recent.first().atStartOfDay(zone).toInstant().toEpochMilli().coerceAtLeast(1L)
                }
            }
            return recent.descendingSet().toList()
        }
        // KMK <--

        // Client fetch dates are only a fallback when source dates are insufficient.
        val dates = recentDates { it.dateUpload }.takeIf { it.size >= 3 }
            ?: recentDates { it.dateFetch }
        val interval = if (dates.size >= 3) {
            val ranges = dates.windowed(2).map { (newer, older) -> ChronoUnit.DAYS.between(older, newer) }.sorted()
            ranges[(ranges.size - 1) / 2].toInt()
        } else {
            7
        }

        return interval.coerceIn(1, MAX_INTERVAL)
    }

    internal fun calculateNextUpdate(
        manga: Manga,
        interval: Int,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
        // KMK -->
        latestRelease: Long? = null,
        // KMK <--
    ): Long {
        // KMK --> A confirmed release can arrive after the entire grace window passed.
        if (interval > 0 && manga.nextUpdate in 1L..window.second &&
            latestRelease != null && latestRelease in 1L..dateTime.toInstant().toEpochMilli()
        ) {
            val releaseDay = Instant.ofEpochMilli(latestRelease).atZone(dateTime.zone).toLocalDate()
            val expectedDay = Instant.ofEpochMilli(manga.nextUpdate).atZone(dateTime.zone).toLocalDate()
            if (releaseDay >= expectedDay) {
                val elapsed = ChronoUnit.DAYS.between(releaseDay, dateTime.toLocalDate())
                val step = increaseInterval(interval, elapsed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), increaseWhenOver = 10)
                val next = releaseDay.plusDays((elapsed / step + 1) * step)
                return next.atStartOfDay(dateTime.zone).toInstant().toEpochMilli()
            }
        }
        // KMK <--
        if (interval != -MANUAL_DISABLE && manga.nextUpdate > 0L && manga.nextUpdate in window.first..window.second) {
            return manga.nextUpdate
        }

        val today = dateTime.toLocalDate()
        val latestDate = if (manga.lastUpdate > 0) {
            Instant.ofEpochMilli(manga.lastUpdate).atZone(dateTime.zone).toLocalDate().coerceAtMost(today)
        } else {
            today
        }
        val elapsedDays = ChronoUnit.DAYS.between(latestDate, today)
        val step = if (interval < 0) {
            interval.toLong().absoluteValue
        } else {
            increaseInterval(interval.coerceIn(1, MAX_INTERVAL), elapsedDays.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), increaseWhenOver = 10).toLong()
        }
        // Use the same effective step for both cycle selection and date arithmetic.
        // Resolve the target midnight in its actual zone, including DST transitions.
        val nextDate = latestDate.plusDays((elapsedDays / step + 1) * step)
        return nextDate.atStartOfDay(dateTime.zone).toInstant().toEpochMilli()
    }

    private fun increaseInterval(delta: Int, timeSinceLatest: Int, increaseWhenOver: Int): Int {
        if (delta >= MAX_INTERVAL) return MAX_INTERVAL

        // double delta again if missed more than 9 check in new delta
        val cycle = timeSinceLatest.floorDiv(delta) + 1
        return if (cycle > increaseWhenOver) {
            increaseInterval(delta * 2, timeSinceLatest, increaseWhenOver)
        } else {
            delta
        }
    }

    companion object {
        const val MAX_INTERVAL = 28

        private const val GRACE_PERIOD = 1L

        // KMK -->
        const val MANUAL_DISABLE = 99999 // 274 years in future
        // KMK <--
    }
}
