package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test

// KMK -->
class RadarSourceBatchesTest {
    @Test
    fun `a full manual scan checks up to four different hosts and retains the source order`() {
        for (count in 1..30) {
            val sources = (1..count).toList()
            val batches = sources.radarSourceBatches(manual = true, canStopAfterPair = false) { "host-$it" }
            check(batches == sources.chunked(4))
            check(batches.flatten() == sources)
        }
    }

    @Test
    fun `background and early stop scans never expand their request budget`() {
        val sources = (1..12).toList()
        check(sources.radarSourceBatches(manual = false, canStopAfterPair = false) { error("host queried") } == sources.chunked(2))
        check(sources.radarSourceBatches(manual = true, canStopAfterPair = true) { error("host queried") } == sources.chunked(2))
    }

    @Test
    fun `shared and unknown hosts keep the original pairs`() {
        val batches = (1..12).toList().radarSourceBatches(manual = true, canStopAfterPair = false) {
            when (it) {
                2, 3 -> "shared"
                8 -> null
                else -> "host-$it"
            }
        }
        check(batches.map { it.size } == listOf(2, 2, 2, 2, 4))
        check(batches.flatten() == (1..12).toList())
    }
}
// KMK <--
