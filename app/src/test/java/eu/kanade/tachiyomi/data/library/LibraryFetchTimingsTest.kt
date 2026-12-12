package eu.kanade.tachiyomi.data.library

// KMK -->
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LibraryFetchTimingsTest {
    @Test
    fun `sleep alone never consumes an awake budget and cancellation cleanup excludes sleep`() {
        var elapsed = 0L
        var awake = 0L
        val timings = LibraryFetchTimings({ elapsed }, { awake })
        assertNull(timings.report())
        val first = timings.Sample(20_000)
        val second = timings.Sample(20_000)
        elapsed = 60_000
        awake = 10_000
        first.finish(false)
        elapsed += 10_000
        awake += 10_000
        second.cancelling()
        elapsed += 5_600
        awake += 600
        second.finish(true)
        assertEquals(
            LibraryFetchReport(2, 75_600, 20_600, 2, 55_000, 1, 1, 600, 1, 1, 600),
            timings.report(),
        )
    }

    @Test
    fun `external stop without budget is not an expired deadline`() {
        var clock = 0L
        val timings = LibraryFetchTimings({ clock }, { clock })
        val fetch = timings.Sample(0)
        clock = 30_000
        fetch.cancelling()
        clock += 250
        fetch.finish(false)
        assertEquals(
            LibraryFetchReport(1, 30_250, 30_250, 0, 0, 0, 0, 0, 1, 0, 250),
            timings.report(),
        )
    }
}
// KMK <--
