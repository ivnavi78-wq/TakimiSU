package eu.kanade.tachiyomi.ui.stats

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.history.model.HistoryUpdate
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

// KMK -->
class ReadingCalendarTest {
    private val zone = ZoneId.of("America/New_York")
    private fun midnight(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun daylightSavingAndMidnight() = runBlocking {
        for ((day, hours) in listOf(LocalDate.of(2026, 3, 8) to 23, LocalDate.of(2026, 11, 1) to 25)) {
            val start = midnight(day)
            val end = midnight(day.plusDays(1))
            val row = HistoryUpdate(11, Date(end), end - start + 60000, "across")
            val calendar = readingCalendar(listOf(row), end, zone)
            check(calendar.durationByDate[day.minusDays(1)] == 60000L)
            check(calendar.durationByDate[day] == hours * 3600000L)
            check(day.plusDays(1) !in calendar.durationByDate)
            check(calendar.currentStreak == 2 && calendar.longestStreak == 2)
            check(calendar.chapterCount == 1 && calendar.heatmap.count { it == 1 } == 2)
            check(calendar.durationByDate.values.sum() == row.sessionReadDuration)
        }
    }

    @Test
    fun localDateBeforeUtcEpoch() = runBlocking {
        val session = HistoryUpdate(1, Date(60_000L), 30_000L, "early")
        val localDay = LocalDate.of(1969, 12, 31)
        for (now in listOf(120_000L, midnight(localDay.plusDays(1)))) {
            val calendar = readingCalendar(listOf(session), now, zone)
            check(calendar.currentStreak == 1 && calendar.longestStreak == 1)
            check(calendar.durationByDate[localDay] == 30_000L && calendar.heatmap.count { it == 1 } == 1)
        }
    }

    @Test
    fun periodBoundsAndRepeatReading() = runBlocking {
        val today = LocalDate.of(2026, 1, 7)
        val now = midnight(today) + 3600000L
        fun row(chapter: Long, ago: Long, id: String) = HistoryUpdate(chapter, Date(midnight(today.minusDays(ago)) + 120000), 60000, id)
        val sessions = listOf(
            row(1, 0, "first"), row(1, 0, "again"), row(2, 1, "two"), row(3, 6, "three"),
            row(4, 7, "four"), row(5, 8, "five"), row(6, 30, "six"),
            row(7, -1, "future"), row(0, 0, "invalid"), row(9, 0, "zero").copy(sessionReadDuration = 0),
        )
        val calendar = readingCalendar(sessions, now, zone)
        check(calendar.weekly == setOf(1L, 2L, 3L) && calendar.monthly == (1L..5L).toSet())
        check(calendar.yearly == (1L..6L).toSet() && calendar.chapterCount == 6)
        check(calendar.currentStreak == 2 && calendar.longestStreak == 3)
        check(calendar.durationByDate[today] == 120000L)
        check(calendar.heatmap.size == 84 && calendar.heatmap.takeLast(5) == listOf(1, -1, -1, -1, -1))
        val empty = readingCalendar(emptyList(), now, zone)
        check(empty.currentStreak == 0 && empty.longestStreak == 0 && empty.heatmap.none { it > 0 })
    }
}
// KMK <--
