package eu.kanade.tachiyomi.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import java.time.Instant
import java.time.ZoneOffset

class TakimiReleasePredictorTest {
    private val now = Instant.parse("2025-02-01T12:00:00Z").toEpochMilli()
    private val day = 86_400_000L

    private fun predict(vararg dates: Long): MangaReleasePrediction? =
        TakimiReleasePredictor.computeForChapters(
            mangaId = 1L,
            title = "Fixture",
            sourceId = 2L,
            sourceName = "Fixture source",
            unreadCount = 0,
            chapters = dates.mapIndexed { i, date ->
                Chapter.create().copy(id = i.toLong() + 1, dateUpload = date)
            },
            nowMs = now,
            zoneId = ZoneOffset.UTC,
        )

    @Test
    fun `weekly releases with enough observations are stable`() {
        val result = requireNotNull(predict(now - 29 * day, now - 22 * day, now - 15 * day, now - 8 * day, now - day))
        assertEquals(7.0, result.medianCycleDays)
        assertEquals(ReleaseStability.HIGH, result.stability)
        assertEquals(now + 6 * day, result.predictedNextMs)
        assertEquals(5, result.sampleCount)
    }

    @Test
    fun `multiple translations uploaded on the same day are not distinct releases`() {
        assertNull(predict(now - day, now - day + 1000, now - day + 2000))
    }

    @Test
    fun `unordered release dates keep the latest upload on each day`() {
        val result = requireNotNull(
            predict(now - day - 1000, now - 8 * day, now - day, (now - 15 * day) / 1000, now - 8 * day - 1000),
        )
        assertEquals(3, result.sampleCount)
        assertEquals(now - day, result.lastReleaseMs)
        assertEquals(7.0, result.medianCycleDays)
        assertEquals(now + 6 * day, result.predictedNextMs)
    }

    @Test
    fun `future timestamps are excluded rather than clamped to today`() {
        assertNull(predict(now - 14 * day, now - 7 * day, now + 60_000L))
    }

    @Test
    fun `three release dates alone do not establish high stability`() {
        val result = requireNotNull(predict(now - 15 * day, now - 8 * day, now - day))
        assertEquals(ReleaseStability.MEDIUM, result.stability)
    }

    @Test
    fun `prediction identity is stable and changes with source or URL`() {
        val identity = requireNotNull(releasePredictionIdentity(2L, "/fixture"))
        assertEquals(identity, releasePredictionIdentity(2L, "/fixture"))
        assertEquals(64, identity.length)
        assertNotEquals(identity, releasePredictionIdentity(3L, "/fixture"))
        assertNotEquals(identity, releasePredictionIdentity(2L, "/other"))
    }

    @Test
    fun `blank URL cannot authorize a prediction`() {
        assertNull(releasePredictionIdentity(2L, " "))
    }
}
