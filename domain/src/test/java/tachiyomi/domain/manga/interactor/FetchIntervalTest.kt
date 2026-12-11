package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.DurationUnit
import kotlin.time.toDuration
import kotlin.time.toJavaDuration

@Execution(ExecutionMode.CONCURRENT)
class FetchIntervalTest {

    private val testTime = ZonedDateTime.parse("2020-01-01T00:00:00Z")
    private val testZoneId = ZoneOffset.UTC
    private var chapter = Chapter.create().copy(
        dateFetch = testTime.toEpochSecond() * 1000,
        dateUpload = testTime.toEpochSecond() * 1000,
    )

    private val fetchInterval = FetchInterval(mockk())

    @Test
    fun `returns default interval of 7 days when not enough distinct days`() {
        val chaptersWithUploadDate = (1..50).map {
            chapterWithTime(chapter, 1.days)
        }
        fetchInterval.calculateInterval(chaptersWithUploadDate, testZoneId) shouldBe 7

        val chaptersWithoutUploadDate = chaptersWithUploadDate.map {
            it.copy(dateUpload = 0L)
        }
        fetchInterval.calculateInterval(chaptersWithoutUploadDate, testZoneId) shouldBe 7
    }

    @Test
    fun `returns interval based on more recent chapters`() {
        val oldChapters = (1..5).map {
            chapterWithTime(chapter, (it * 7).days) // Would have interval of 7 days
        }
        val newChapters = (1..10).map {
            chapterWithTime(chapter, oldChapters.lastUploadOffset() + it.days)
        }

        val chapters = oldChapters + newChapters

        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 1
    }

    @Test
    fun `returns interval based on smaller subset of recent chapters if very few chapters`() {
        val oldChapters = (1..3).map {
            chapterWithTime(chapter, (it * 7).days)
        }
        // Significant gap between chapters
        val newChapters = (1..3).map {
            chapterWithTime(chapter, oldChapters.lastUploadOffset() + 365.days + (it * 7).days)
        }

        val chapters = oldChapters + newChapters

        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 7
    }

    @Test
    fun `returns interval of 7 days when multiple chapters in 1 day`() {
        val chapters = (1..10).map {
            chapterWithTime(chapter, 10.hours)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 7
    }

    @Test
    fun `returns interval of 7 days when multiple chapters in 2 days`() {
        val chapters = (1..2).map {
            chapterWithTime(chapter, 1.days)
        } + (1..5).map {
            chapterWithTime(chapter, 2.days)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 7
    }

    @Test
    fun `returns interval of 1 day when chapters are released every 1 day`() {
        val chapters = (1..20).map {
            chapterWithTime(chapter, it.days)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 1
    }

    @Test
    fun `returns interval of 1 day when delta is less than 1 day`() {
        val chapters = (1..20).map {
            chapterWithTime(chapter, (15 * it).hours)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 1
    }

    @Test
    fun `returns interval of 2 days when chapters are released every 2 days`() {
        val chapters = (1..20).map {
            chapterWithTime(chapter, (2 * it).days)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 2
    }

    @Test
    fun `returns interval with floored value when interval is decimal`() {
        val chaptersWithUploadDate = (1..5).map {
            chapterWithTime(chapter, (25 * it).hours)
        }
        fetchInterval.calculateInterval(chaptersWithUploadDate, testZoneId) shouldBe 1

        val chaptersWithoutUploadDate = chaptersWithUploadDate.map {
            it.copy(dateUpload = 0L)
        }
        fetchInterval.calculateInterval(chaptersWithoutUploadDate, testZoneId) shouldBe 1
    }

    @Test
    fun `returns interval of 2 days when chapters are released just below every 2 days`() {
        val chapters = (1..20).map {
            chapterWithTime(chapter, (43 * it).hours)
        }
        fetchInterval.calculateInterval(chapters, testZoneId) shouldBe 2
    }

    @Test
    fun `backoff computes a future date using the effective interval`() {
        val manga = Manga.create().copy(lastUpdate = testTime.toInstant().toEpochMilli())
        val now = testTime.plusDays(100)
        val next = fetchInterval.calculateNextUpdate(manga, 1, now, fetchInterval.getWindow(now))
        next shouldBe testTime.plusDays(112).toInstant().toEpochMilli()
    }

    @Test
    fun `next release midnight uses the target day offset`() {
        val now = ZonedDateTime.parse("2025-03-08T12:00:00-05:00[America/New_York]")
        val manga = Manga.create().copy(lastUpdate = now.toInstant().toEpochMilli())
        val next = fetchInterval.calculateNextUpdate(manga, -2, now, fetchInterval.getWindow(now))
        next shouldBe now.toLocalDate().plusDays(2).atStartOfDay(now.zone).toInstant().toEpochMilli()
    }

    @Test
    fun `invalid zero interval and future last update do not schedule in the past`() {
        val manga = Manga.create().copy(lastUpdate = testTime.plusDays(100).toInstant().toEpochMilli())
        val next = fetchInterval.calculateNextUpdate(manga, 0, testTime, fetchInterval.getWindow(testTime))
        next shouldBe testTime.plusDays(1).toInstant().toEpochMilli()
    }

    @Test
    fun `sufficient upload dates take precedence over more frequent fetch dates`() {
        val chapters = (0..4).map {
            chapterWithTime(chapter, (it * 7).days).copy(
                dateFetch = testTime.plusDays(it.toLong()).toInstant().toEpochMilli(),
            )
        }
        val now = testTime.plusDays(28).toInstant().toEpochMilli()
        fetchInterval.calculateInterval(chapters, testZoneId, now) shouldBe 7
    }

    @Test
    fun `future source dates do not replace observed release intervals`() {
        val observed = (0..4).map { chapterWithTime(chapter, (it * 7).days) }
        val future = (1..10).map { chapterWithTime(chapter, (100 + it).days) }
        val now = testTime.plusDays(28).toInstant().toEpochMilli()
        fetchInterval.calculateInterval(observed + future, testZoneId, now) shouldBe 7
    }

    @Test
    fun `future fetch dates are excluded from fallback calculation`() {
        val observed = (0..4).map { chapterWithTime(chapter, (it * 7).days).copy(dateUpload = 0L) }
        val future = (1..10).map { chapterWithTime(chapter, (100 + it).days).copy(dateUpload = 0L) }
        val now = testTime.plusDays(28).toInstant().toEpochMilli()
        fetchInterval.calculateInterval(observed + future, testZoneId, now) shouldBe 7
    }

    @Test
    fun `disabled interval does not preserve an old near term update date`() {
        val manga = Manga.create().copy(
            lastUpdate = testTime.toInstant().toEpochMilli(),
            nextUpdate = testTime.toInstant().toEpochMilli(),
            fetchInterval = -FetchInterval.MANUAL_DISABLE,
        )
        val next = fetchInterval.calculateNextUpdate(manga, manga.fetchInterval, testTime, fetchInterval.getWindow(testTime))
        next shouldBe testTime.plusDays(FetchInterval.MANUAL_DISABLE.toLong()).toInstant().toEpochMilli()
    }

    // KMK -->
    @Test
    fun `only a new release reaching the expected day advances an automatic due date`() {
        val day = ZonedDateTime.parse("2025-03-08T00:00:00-05:00[America/New_York]")
        val due = day.toInstant().toEpochMilli()
        val now = day.plusHours(12)
        val window = fetchInterval.getWindow(now)
        val manga = Manga.create().copy(nextUpdate = due)

        fun next(release: Long?, interval: Int = 7) =
            fetchInterval.calculateNextUpdate(manga, interval, now, window, release)

        next(due) shouldBe day.plusDays(7).toInstant().toEpochMilli()
        next(null) shouldBe due
        next(due - 1) shouldBe due
        next(now.plusDays(1).toInstant().toEpochMilli()) shouldBe due
        next(due, -7) shouldBe due
    }
    // KMK <--

    // KMK -->
    @Test
    fun `late release after missed checks starts the next cycle on its release day`() {
        val now = testTime.plusDays(100)
        val manga = Manga.create().copy(
            lastUpdate = testTime.toInstant().toEpochMilli(),
            nextUpdate = testTime.plusDays(7).toInstant().toEpochMilli(),
        )
        val release = now.minusDays(2)
        fetchInterval.calculateNextUpdate(manga, 7, now, fetchInterval.getWindow(now), release.toInstant().toEpochMilli()) shouldBe
            release.plusDays(7).toInstant().toEpochMilli()
    }
    // KMK <--

    private fun chapterWithTime(chapter: Chapter, duration: Duration): Chapter {
        val newTime = testTime.plus(duration.toJavaDuration()).toEpochSecond() * 1000
        return chapter.copy(dateFetch = newTime, dateUpload = newTime)
    }

    private fun List<Chapter>.lastUploadOffset() =
        (last().dateUpload - testTime.toInstant().toEpochMilli()).toDuration(DurationUnit.MILLISECONDS)
}
