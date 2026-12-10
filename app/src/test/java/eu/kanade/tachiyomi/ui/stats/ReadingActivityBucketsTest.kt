package eu.kanade.tachiyomi.ui.stats

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ReadingActivityBucketsTest {
    @Test
    fun `week retains every day and empty intervals`() {
        val start = LocalDate.of(2026, 12, 4)
        val buckets = readingActivityBuckets(
            start,
            start.plusDays(6),
            mapOf(start to 60_000L, start.plusDays(6) to 120_000L),
            1,
        )
        assertEquals(listOf(60_000L, 0L, 0L, 0L, 0L, 0L, 120_000L), buckets.map { it.durationMs })
    }

    @Test
    fun `thirty days group into six complete five-day intervals`() {
        val start = LocalDate.of(2026, 11, 11)
        val buckets = readingActivityBuckets(
            start,
            start.plusDays(29),
            mapOf(start.plusDays(4) to 1L, start.plusDays(5) to 2L, start.plusDays(29) to 3L),
            5,
        )
        assertEquals(listOf(1L, 2L, 0L, 0L, 0L, 3L), buckets.map { it.durationMs })
    }

    @Test
    fun `calendar year includes partial final month and ignores future activity`() {
        val start = LocalDate.of(2024, 1, 1)
        val end = LocalDate.of(2024, 12, 10)
        val buckets = readingActivityBuckets(
            start,
            end,
            mapOf(
                LocalDate.of(2024, 2, 29) to 40L,
                end to 20L,
                end.plusDays(1) to 100L,
            ),
            null,
        )
        assertEquals(12, buckets.size)
        assertEquals(40L, buckets[1].durationMs)
        assertEquals(20L, buckets.last().durationMs)
        assertEquals(60L, buckets.sumOf { it.durationMs })
    }
}
