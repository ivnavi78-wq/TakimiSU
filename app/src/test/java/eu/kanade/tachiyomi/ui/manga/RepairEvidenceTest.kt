package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

class RepairEvidenceTest {
    private val changed = RadarErrorCategory.URL_OR_404

    @Test
    fun `repair requires spaced evidence and authorization is consumed`() {
        val evidence = RepairEvidence()
        check(!evidence.observe(1, 2, "/a", changed, 1000))
        check(!evidence.observe(1, 2, "/a", changed, 60_999))
        check(evidence.observe(1, 2, "/a", changed, 61_000))
        check(!evidence.observe(1, 2, "/a", changed, 61_001))
    }

    @Test
    fun `success temporary failure and identity changes invalidate observations`() {
        val evidence = RepairEvidence()
        check(!evidence.observe(1, 2, "/a", changed, 1000))
        evidence.clear(1)
        check(!evidence.observe(1, 2, "/a", changed, 61_000))
        check(!evidence.observe(1, 2, "/a", null, 62_000))
        check(!evidence.observe(1, 2, "/a", changed, 123_000))
        check(!evidence.observe(1, 2, "/b", changed, 124_000))
        check(!evidence.observe(1, 2, "/a", changed, 184_000))
    }

    @Test
    fun `expired or reversed clock evidence cannot authorize repair`() {
        val evidence = RepairEvidence()
        check(!evidence.observe(1, 2, "/a", changed, 1000))
        check(!evidence.observe(1, 2, "/a", changed, 1000 + RadarHealthPolicy.FAILURE_WINDOW_MS))
        check(!evidence.observe(1, 2, "/a", changed, 500))
    }

    @Test
    fun `temporary nested causes veto url change evidence`() {
        for (cause in listOf(
            IOException("HTTP 429"),
            IOException("Cloudflare challenge"),
            IOException("HTTP 451"),
            IOException("Login required"),
            SocketTimeoutException("timeout"),
            java.io.InterruptedIOException("timeout"),
            CancellationException("cancelled"),
            IOException("No chapters"),
        )) {
            check(AutomaticRepairPolicy.category(IOException("HTTP 404", cause), false, false) == null)
        }
        check(AutomaticRepairPolicy.category(IOException("HTTP 404"), false, true) == null)
    }

    // KMK -->
    @Test
    fun `ambiguous not found responses break the evidence chain even after repeated checks`() {
        val evidence = RepairEvidence()
        check(!evidence.observe(1, 2, "/a", changed, 0))
        val errors = listOf(
            IOException("HTTP 404. Необходима авторизация через WebView"),
            IOException("HTTP 404", IOException("Please sign in")),
            IOException("HTTP 404", IOException("HTTP 401")),
        )
        errors.forEachIndexed { index, error ->
            val category = AutomaticRepairPolicy.category(error, false, false)
            check(category == null)
            check(!evidence.observe(1, 2, "/a", category, (index + 1) * 61_000L))
        }
        check(!evidence.observe(1, 2, "/a", changed, 300_000))
    }
    // KMK <--

    @Test
    fun `only explicit url failure or local missing source qualifies`() {
        check(AutomaticRepairPolicy.category(IOException("wrapper", IOException("HTTP 410")), false, false) == changed)
        check(AutomaticRepairPolicy.category(IOException("source not found"), false, false) == null)
        check(AutomaticRepairPolicy.category(null, false, false) == null)
        check(AutomaticRepairPolicy.category(null, true, false) == RadarErrorCategory.DEAD_OR_MISSING_SOURCE)
    }

    @Test
    fun `active repair excludes later evidence until its owner finishes`() {
        val evidence = RepairEvidence()
        check(evidence.begin(1, 2, "/a", changed, 1000) == null)
        val first = checkNotNull(evidence.begin(1, 2, "/a", changed, 61_000))
        check(evidence.isCurrent(first))
        evidence.clear(1)
        check(!evidence.isCurrent(first))
        check(evidence.begin(1, 2, "/b", changed, 122_000) == null)
        check(evidence.begin(1, 2, "/b", changed, 183_000) == null)
        evidence.finish(first)
        check(evidence.begin(1, 2, "/b", changed, 184_000) == null)
        val second = checkNotNull(evidence.begin(1, 2, "/b", changed, 244_000))
        evidence.finish(first)
        check(evidence.isCurrent(second))
        check(evidence.begin(1, 2, "/b", changed, 305_000) == null)
        evidence.finish(second)
        check(evidence.begin(1, 2, "/b", changed, 306_000) == null)
    }

    @Test
    fun `two concurrent callers cannot both own automatic repair`() {
        val evidence = RepairEvidence()
        check(evidence.begin(1, 2, "/a", changed, 1000) == null)
        val barrier = java.util.concurrent.CyclicBarrier(2)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val attempts = (1..2).map {
                pool.submit<RepairEvidence.Lease?> {
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    evidence.begin(1, 2, "/a", changed, 61_000)
                }
            }
            val results = attempts.map { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            check(results.count { it != null } == 1)
            evidence.finish(checkNotNull(results.first { it != null }))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `different manga repairs have independent ownership`() {
        val evidence = RepairEvidence()
        for (id in 1L..2L) check(evidence.begin(id, 3, "/a", changed, 1000) == null)
        val first = checkNotNull(evidence.begin(1, 3, "/a", changed, 61_000))
        val second = checkNotNull(evidence.begin(2, 3, "/a", changed, 61_000))
        evidence.finish(first)
        evidence.finish(second)
    }

    @Test
    fun `revoked authorization cannot run persistence callback`() {
        val evidence = RepairEvidence()
        check(evidence.begin(1, 2, "/a", changed, 1000) == null)
        val lease = checkNotNull(evidence.begin(1, 2, "/a", changed, 61_000))
        evidence.clear(1)
        check(!evidence.commitIfCurrent(lease) { error("Revoked repair wrote data") })
        evidence.finish(lease)
    }

    @Test
    fun `commit authorization is single use even after a rejected write`() {
        val evidence = RepairEvidence()
        check(evidence.begin(1, 2, "/a", changed, 1000) == null)
        val lease = checkNotNull(evidence.begin(1, 2, "/a", changed, 61_000))
        var writes = 0
        check(
            !evidence.commitIfCurrent(lease) {
                writes++
                false
            },
        )
        check(
            !evidence.commitIfCurrent(lease) {
                writes++
                true
            },
        )
        check(writes == 1)
        evidence.finish(lease)
    }

    @Test
    fun `persistence exception consumes authorization and owner can release`() {
        val evidence = RepairEvidence()
        check(evidence.begin(1, 2, "/a", changed, 1000) == null)
        val lease = checkNotNull(evidence.begin(1, 2, "/a", changed, 61_000))
        org.junit.jupiter.api.Assertions.assertThrows(IOException::class.java) {
            evidence.commitIfCurrent(lease) { throw IOException("fixture") }
        }
        check(!evidence.isCurrent(lease))
        check(!evidence.commitIfCurrent(lease) { error("Repeated repair") })
        evidence.finish(lease)
        check(evidence.begin(1, 2, "/a", changed, 62_000) == null)
        checkNotNull(evidence.begin(1, 2, "/a", changed, 122_000))
    }

    @Test
    fun `long running overlapping requests cannot manufacture independent evidence`() {
        val evidence = RepairEvidence()
        val first = checkNotNull(evidence.startProbe(1, 2, "/a", 1000))
        check(evidence.startProbe(1, 2, "/a", 61_000) == null)
        check(evidence.completeProbe(first, changed, 70_000) == null)
        val tooSoon = checkNotNull(evidence.startProbe(1, 2, "/a", 71_000))
        check(evidence.completeProbe(tooSoon, changed, 135_000) == null)
        val independent = checkNotNull(evidence.startProbe(1, 2, "/a", 136_000))
        val lease = checkNotNull(evidence.completeProbe(independent, changed, 137_000))
        evidence.finish(lease)
    }

    @Test
    fun `cancelled and stale probes cannot count as completed observations`() {
        val evidence = RepairEvidence()
        val cancelled = checkNotNull(evidence.startProbe(1, 2, "/a", 1000))
        evidence.abandonProbe(cancelled)
        val next = checkNotNull(evidence.startProbe(1, 2, "/a", 62_000))
        check(evidence.completeProbe(cancelled, changed, 63_000) == null)
        evidence.abandonProbe(cancelled)
        check(evidence.startProbe(1, 2, "/a", 64_000) == null)
        check(evidence.completeProbe(next, changed, 65_000) == null)
        val fresh = checkNotNull(evidence.startProbe(1, 2, "/a", 125_000))
        evidence.finish(checkNotNull(evidence.completeProbe(fresh, changed, 126_000)))
    }

    @Test
    fun `recovery during a probe invalidates its delayed failure`() {
        val evidence = RepairEvidence()
        val first = checkNotNull(evidence.startProbe(1, 2, "/a", 1000))
        check(evidence.completeProbe(first, changed, 2000) == null)
        val stale = checkNotNull(evidence.startProbe(1, 2, "/a", 62_000))
        evidence.clear(1)
        check(evidence.completeProbe(stale, changed, 63_000) == null)
        val next = checkNotNull(evidence.startProbe(1, 2, "/a", 124_000))
        check(evidence.completeProbe(next, changed, 125_000) == null)
    }

    @Test
    fun `probe starting before previous result cannot authorize after a delayed completion`() {
        val evidence = RepairEvidence()
        val first = checkNotNull(evidence.startProbe(1, 2, "/a", 1000))
        check(evidence.completeProbe(first, changed, 5000) == null)
        val reversed = checkNotNull(evidence.startProbe(1, 2, "/a", 4000))
        check(evidence.completeProbe(reversed, changed, 70_000) == null)
        val fresh = checkNotNull(evidence.startProbe(1, 2, "/a", 130_000))
        evidence.finish(checkNotNull(evidence.completeProbe(fresh, changed, 131_000)))
    }
}
