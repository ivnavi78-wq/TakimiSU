package eu.kanade.tachiyomi.data.library

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryUpdateSummaryTest {
    private fun sample(status: String = "completed") = LibraryUpdateSummary(
        elapsedMillis = 754_000L,
        queued = 100,
        successful = 70,
        deferred = 10,
        skipped = 5,
        failed = 5,
        newTitles = 3,
        newChapters = 12L,
        status = status,
    )

    @Test
    fun `partial outcome is not reported as complete success`() {
        val summary = sample()
        assertEquals(10, summary.unfinished)
        assertTrue(summary.displayText().contains("Завершено частично"))
        assertTrue(summary.displayText().contains("12 мин 34 с"))
    }

    @Test
    fun `cancelled update retains unfinished count`() {
        val summary = sample("cancelled")
        assertEquals(10, summary.unfinished)
        assertTrue(summary.displayText().contains("Отменено"))
    }

    @Test
    fun `summary round trip and malformed local value`() {
        val summary = sample()
        assertEquals(summary, LibraryUpdateSummary.decode(Json.encodeToString(LibraryUpdateSummary.serializer(), summary)))
        assertNull(LibraryUpdateSummary.decode("invalid"))
    }
}
