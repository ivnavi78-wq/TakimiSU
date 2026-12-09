package tachiyomi.domain.manga.interactor

import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.absoluteValue

class FetchInterval(
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    suspend fun toMangaUpdate(
        manga: Manga,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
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
        val nextUpdate = calculateNextUpdate(manga, interval, dateTime, currentWindow)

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

        val uploadDates = chapters.asSequence()
            .filter { it.dateUpload in 1L..nowMillis }
            .sortedByDescending { it.dateUpload }
            .map {
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.dateUpload), zone)
                    .toLocalDate()
                    .atStartOfDay()
            }
            .distinct()
            .take(chapterWindow)
            .toList()

        val fetchDates = chapters.asSequence()
            .filter { it.dateFetch in 1L..nowMillis }
            .sortedByDescending { it.dateFetch }
            .map {
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.dateFetch), zone)
                    .toLocalDate()
                    .atStartOfDay()
            }
            .distinct()
            .take(chapterWindow)
            .toList()

        val interval = when {
            // Enough upload date from source
            uploadDates.size >= 3 -> {
                val ranges = uploadDates.windowed(2).map { x -> x[1].until(x[0], ChronoUnit.DAYS) }.sorted()
                ranges[(ranges.size - 1) / 2].toInt()
            }
            // Enough fetch date from client
            fetchDates.size >= 3 -> {
                val ranges = fetchDates.windowed(2).map { x -> x[1].until(x[0], ChronoUnit.DAYS) }.sorted()
                ranges[(ranges.size - 1) / 2].toInt()
            }
            // Default to 7 days
            else -> 7
        }

        return interval.coerceIn(1, MAX_INTERVAL)
    }

    internal fun calculateNextUpdate(
        manga: Manga,
        interval: Int,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
    ): Long {
        // A restored disabled entry may still have an old near-term nextUpdate.
        // Do not preserve that date as though it were a normal scheduling window.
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
