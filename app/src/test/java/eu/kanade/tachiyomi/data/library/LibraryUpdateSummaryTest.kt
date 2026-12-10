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
    fun `queue selection explains the difference without counting excluded titles as unfinished`() {
        val summary = sample().copy(
            librarySize = 1813,
            selectedScopeSize = 600,
            queueExclusions = mapOf("unread" to 400, "completed" to 100),
        )
        assertEquals(10, summary.unfinished)
        assertTrue(summary.queueSelectionText().orEmpty().contains("Вне выбранной области: 1213"))
        assertTrue(summary.queueSelectionText().orEmpty().contains("Исключено до очереди: 500"))
        assertTrue(summary.queueSelectionText().orEmpty().contains("Есть непрочитанные главы: 400"))
        assertNull(sample().queueSelectionText())
    }

    @Test
    fun `local processing errors remain distinct from source timeouts`() {
        val summary = sample().copy(failureReasons = mapOf("local_update" to 2, "timeout" to 1, "http_502" to 2))
        assertTrue(summary.failureReasonText().contains("Ошибка локальной обработки глав: 2"))
        assertTrue(summary.failureReasonText().contains("Таймаут сетевого запроса: 1"))
        assertTrue(summary.failureReasonText().contains("HTTP 502: 2"))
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
