package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibrarySourcePhaseTimingsTest {
    // KMK -->
    @Test
    fun `actual responses do not inflate failed title or extension counts`() {
        val timings = LibrarySourcePhaseTimings()
        val stages = eu.kanade.tachiyomi.network.LibraryCallCancellation.NotFoundStage.entries
        for (stage in stages) timings.recordNotFound(stage)
        assertEquals(stages.associate { "response_404." + it.name.lowercase() to 1 }, timings.failureDetails())
        assertTrue(timings.snapshot().isEmpty())
    }

    @Test
    fun `deadlines transport and wrapped login appear at their own stage without counting cancelled siblings`() = runBlocking {
        val timings = LibrarySourcePhaseTimings()
        val part = eu.kanade.tachiyomi.source.CatalogueUpdatePlan.Part.DETAILS
        timings.recordRemotePart(part, 0, Exception("Серия с старого API/URL"))
        timings.recordRemotePart(part, 0, CancellationException("private"))
        for (error in listOf(LibraryFetchDeadline(), java.net.SocketTimeoutException("timeout"), Exception("HTTP 404", Exception("Please sign in")))) {
            val actual = runCatching {
                timings.measurePhase(LibrarySourcePhaseTimings.Phase.REMOTE_FETCH) { throw error }
            }.exceptionOrNull()
            assertTrue(actual === error)
        }
        assertEquals(
            mapOf("fetch.title_deadline" to 1, "deadline.unobserved" to 1, "fetch.socket_timeout" to 1, "fetch.http_404_login_hint" to 1, "metadata.legacy_api" to 1),
            timings.failureDetails(),
        )
        assertEquals(3L, timings.snapshot()["remote_fetch_failed"]?.count)
    }

    @Test
    fun `deadline event is frozen before socket cleanup and the extra worker is counted once`() = runBlocking {
        var clock = 0L
        val timing = LibrarySourcePhaseTimings { clock }
        val sample = LibraryFetchTimings({ clock }, { clock }).Sample(20_000)
        sample.httpEvent(eu.kanade.tachiyomi.network.LibraryCallCancellation.Event.REQUEST)
        sample.cancelling()
        sample.httpEvent(eu.kanade.tachiyomi.network.LibraryCallCancellation.Event.FAILED)
        timing.recordFailure("fetch", LibraryFetchDeadline(sample.lastEventAtCancellation))
        assertEquals(mapOf("fetch.title_deadline" to 1, "deadline.request" to 1), timing.failureDetails())
        timing.measurePhase(LibrarySourcePhaseTimings.Phase.ADAPTIVE_REFRESH) { clock = 4L }
        timing.measurePhase(LibrarySourcePhaseTimings.Phase.TITLE_REFRESH) { clock = 13L }
        assertEquals(LibraryUpdateSummary.PhaseTiming(2, 13), timing.snapshot()["title_refresh"])
        assertEquals(LibraryUpdateSummary.PhaseTiming(1, 4), timing.snapshot()["adaptive_refresh"])
    }

    @Test
    fun `saved reasons never echo journal or log text`() {
        val signal = eu.kanade.tachiyomi.network.SourceFailureSignal
        assertEquals("legacy_api", signal.journalReason("Серия со старого API/URL. Перенесите/мигрируйте"))
        assertEquals("http_404_login_hint", signal.journalReason("HTTP error 404. Для просмотра необходима авторизация"))
        assertEquals("http_401", signal.journalReason("HTTP 401"))
        assertEquals("licensed_empty", signal.journalReason("Лицензировано - Нет глав"))
        assertEquals("unclassified", signal.journalReason("https://private.invalid/войдите/401 secret"))
        assertEquals("missing_message", signal.journalReason(null))
        val log = "[date] Portable metadata: state\n[date] Library entry: secret\n[time] secret\nsecret"
        assertEquals(mapOf("portable_state" to 1, "library_entry" to 1, "unclassified" to 1), LibraryDiagnosticEvidence.restoreReasons(log))
    }

    @Test
    fun `wrapped DNS failures retain both the transport reason and the chapter stage`() {
        val error = IllegalStateException("extension", java.net.UnknownHostException())
        assertEquals("dns", eu.kanade.tachiyomi.network.SourceFailureSignal.failureKind(error))
        val timings = LibrarySourcePhaseTimings()
        timings.recordRemotePart(eu.kanade.tachiyomi.source.CatalogueUpdatePlan.Part.CHAPTERS, 9L, error)
        assertEquals(LibraryUpdateSummary.PhaseTiming(1L, 9L), timings.snapshot()["remote_chapters_failed"])
        assertTrue("remote_metadata_failed" !in timings.snapshot())
    }
    // KMK <--

    @Test
    fun `overlapping phases record worker sums rather than elapsed source time`() {
        var now = 0L
        val timings = LibrarySourcePhaseTimings { now }
        val phase = LibrarySourcePhaseTimings.Phase.REMOTE_FETCH
        val first = timings.start()
        now = 10L
        val second = timings.start()
        now = 40L
        timings.finish(phase, first)
        now = 60L
        timings.finish(phase, second)
        assertEquals(
            mapOf("remote_fetch" to LibraryUpdateSummary.PhaseTiming(2L, 90L)),
            timings.snapshot(),
        )
    }

    @Test
    fun `failed phases are counted and cancellation propagates`() = runBlocking {
        var now = 0L
        val timings = LibrarySourcePhaseTimings { now }
        val cancellation = CancellationException("fixture")
        val error = runCatching {
            timings.measurePhase(LibrarySourcePhaseTimings.Phase.LOCAL_APPLY) {
                now = 20L
                throw cancellation
            }
        }.exceptionOrNull()
        assertTrue(error === cancellation)
        assertEquals(
            LibraryUpdateSummary.PhaseTiming(1L, 20L),
            timings.snapshot()["local_apply"],
        )
        val disabled: LibrarySourcePhaseTimings? = null
        assertEquals(42, disabled.measurePhase(LibrarySourcePhaseTimings.Phase.REMOTE_FETCH) { 42 })
    }
}
