package eu.kanade.tachiyomi.ui.reader.loader

import org.junit.jupiter.api.Test

// KMK -->
class PageListRecoveryTest {
    private val old = PageListRecovery.Row("/old", "Глава 7", 7.0, "A", null)
    private val fresh = old.copy(url = "/new")

    @Test
    fun onlyRetryOneChangedAndVerifiedRequest() {
        fun find(vararg rows: PageListRecovery.Row) = PageListRecovery.replacement(old, rows.toList(), false)
        check(find(fresh) == 0)
        check(find(old.copy(memo = "updated")) == 0)
        check(find(old) == null && find(old, fresh) == null)
        check(find(fresh, fresh.copy(url = "/other")) == null)
        check(find(fresh.copy(team = "B")) == null)
        check(find(fresh.copy(name = "Том 2 Глава 7")) == null)
        check(find(fresh.copy(number = 8.0)) == null)
        check(find(fresh.copy(url = "")) == null)
        check(PageListRecovery.replacement(old, listOf(fresh), true) == null)
        check(PageListRecovery.replacement(old, listOf(old.copy(memo = "fresh")), true) == 0)
    }

    @Test
    fun distinguishMissingPagesFromUnrelatedFailures() {
        val missing = IllegalArgumentException("Field 'pages' is required for type Pages, but it was missing at path: $.data")
        check(PageListRecovery.failure(RuntimeException(missing)) == PageListRecovery.Failure.MISSING_PAGES)
        check(PageListRecovery.failure(NullPointerException()) == PageListRecovery.Failure.NULL_DATA)
        check(PageListRecovery.failure(IllegalStateException("Field 'title' is required")) == null)
        check(PageListRecovery.failure(java.io.IOException("HTTP 401")) == null)
    }
}
// KMK <--
