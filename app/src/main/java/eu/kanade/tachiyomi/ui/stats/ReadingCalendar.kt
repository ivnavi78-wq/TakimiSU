package eu.kanade.tachiyomi.ui.stats

import kotlinx.coroutines.ensureActive
import tachiyomi.domain.history.model.HistoryUpdate
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

// KMK -->
internal class ReadingCalendar(
    val today: LocalDate,
    val yearStart: LocalDate,
    val weekly: Set<Long>,
    val monthly: Set<Long>,
    val yearly: Set<Long>,
    val durationByDate: Map<LocalDate, Long>,
    val totalDuration: Double,
    val chapterCount: Int,
    val heatmap: List<Int>,
    val currentStreak: Int,
    val longestStreak: Int,
)

/** Sessions have unique persistent IDs. Split half-open intervals at local midnight, including DST. */
internal suspend fun readingCalendar(sessions: List<HistoryUpdate>, now: Long, zone: ZoneId): ReadingCalendar {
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
    var scopedDurationMs = 0.0
    val scopedChapterIds = HashSet<Long>()

    for (session in sessions) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val end = session.readAt.time
        val duration = session.sessionReadDuration
        if (session.chapterId <= 0L || end !in 1L..now || duration !in 1L..minOf(end, 7L * 86_400_000L)) continue
        val start = end - duration
        scopedDurationMs += duration.toDouble()
        scopedChapterIds += session.chapterId
        if (end > day7Cutoff) {
            chapters7Ids += session.chapterId
        }
        if (end > day30Cutoff) {
            chapters30Ids += session.chapterId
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
                dailyDuration[day] = (dailyDuration[day] ?: 0L) + (segmentEnd - cursor)
            }
            cursor = segmentEnd
        }
    }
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
    return ReadingCalendar(
        todayDate, yearStart, chapters7Ids, chapters30Ids, chaptersYearIds, dailyDuration,
        scopedDurationMs, scopedChapterIds.size, heatmapDays, currentStreak, longestStreak,
    )
}
// KMK <--
