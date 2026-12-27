package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RadarErrorPolicyTest {
    // KMK -->
    @Test
    fun newMissingCardStartsDiscoveryOnly() {
        val guest = "HTTP error 404. Необходима авторизация через WebView"
        check(RadarErrorPolicy.shouldInspectMissingLink(guest))
        check(RadarErrorPolicy.shouldInspectMissingLink("HTTP 404"))
        check(RadarErrorPolicy.repairCategory(guest) == RadarErrorCategory.TEMPORARY_OR_AUTH)
        for (error in listOf("HTTP 401", "HTTP 403", "HTTP 429", "HTTP 451", "HTTP 503", "timeout", "Chapter 404")) {
            check(!RadarErrorPolicy.shouldInspectMissingLink(error))
        }
    }
    // KMK <--

    @Test
    fun `translated generic WebView advice is not evidence of login`() {
        for (message in listOf("HTTP 404, проверьте сайт в WebView", "HTTP 404, check website in WebView")) {
            assertEquals(RadarErrorPolicy.Kind.URL_CHANGED, RadarErrorPolicy.classify(message))
        }
        assertEquals(RadarErrorPolicy.Kind.TEMPORARY_NETWORK, RadarErrorPolicy.classify("HTTP 503, check website in WebView"))
        assertEquals(RadarErrorPolicy.Kind.AUTH_REQUIRED, RadarErrorPolicy.classify("HTTP 401, проверьте сайт в WebView"))
    }

    @Test
    fun `restricted content is not proof of dead source`() {
        assertEquals(RadarErrorPolicy.Kind.ACCESS_RESTRICTED, RadarErrorPolicy.classify("HTTP error 451"))
        assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory("HTTP error 451"))
    }

    // KMK -->
    @Test
    fun `confirmed authentication takes precedence over missing URL hints`() {
        assertEquals(RadarErrorPolicy.Kind.AUTH_REQUIRED, RadarErrorPolicy.classify("HTTP 404. Please sign in. HTTP 401"))
        assertEquals(RadarErrorPolicy.Kind.AUTH_REQUIRED, RadarErrorPolicy.classify("HTTP 403: login required"))
        assertEquals(RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT, RadarErrorPolicy.classify("HTTP error 404. Необходима авторизация через WebView"))
        assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory("HTTP 404: login required"))
    }

    @Test
    fun `login prompts on missing pages stay out of automatic repair`() {
        for (prompt in listOf("Требуется вход", "Войдите в аккаунт", "Please sign in", "You are not logged in", "Authorization required")) {
            assertEquals(RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT, RadarErrorPolicy.classify("HTTP 404. $prompt"))
            assertEquals(RadarErrorPolicy.Kind.AUTH_REQUIRED, RadarErrorPolicy.classify(prompt))
            assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory("HTTP 404. $prompt"))
        }
        assertEquals(RadarErrorCategory.URL_OR_404, RadarErrorPolicy.repairCategory("HTTP 404. Series not found"))
    }
    // KMK <--

    @Test
    fun `empty chapters are ambiguous`() {
        assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory("HTTP 404 · Не найден список глав ветки перевода"))
        assertEquals(RadarErrorPolicy.Kind.EMPTY_CHAPTERS, RadarErrorPolicy.classify("Нет глав"))
        assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory("No chapters"))
    }

    @Test
    fun `explicit obsolete URL remains repairable`() {
        assertEquals(RadarErrorCategory.URL_OR_404, RadarErrorPolicy.repairCategory("Серия сохранена со старого API/URL"))
        assertEquals(RadarErrorCategory.URL_OR_404, RadarErrorPolicy.repairCategory("HTTP error 404"))
        assertEquals(RadarErrorCategory.URL_OR_404, RadarErrorPolicy.repairCategory("Manga not found"))
    }

    @Test
    fun `missing extension remains distinguishable`() {
        assertEquals(RadarErrorCategory.DEAD_OR_MISSING_SOURCE, RadarErrorPolicy.repairCategory("Источник не найден"))
    }

    @Test
    fun `network errors and arbitrary digits do not trigger repair`() {
        assertEquals(RadarErrorPolicy.Kind.TEMPORARY_NETWORK, RadarErrorPolicy.classify("Connection closed"))
        assertEquals(RadarErrorPolicy.Kind.TEMPORARY_NETWORK, RadarErrorPolicy.classify("Source 123 is cooling down"))
        assertEquals(RadarErrorPolicy.Kind.UNKNOWN, RadarErrorPolicy.classify("Failed to parse item 404"))
    }

    // KMK -->
    @Test
    fun partialTransportEvidenceVetoesAutomaticRepair() {
        for (error in listOf(
            "source not found, HTTP 503",
            "HTTP 404, retry HTTP status code 429",
            "HTTP 410, redirected to HTTP 403",
            "source not found: connection reset",
            "источник не найден, таймаут",
            "HTTP 404, HTTP 451",
        )) {
            assertEquals(RadarErrorCategory.TEMPORARY_OR_AUTH, RadarErrorPolicy.repairCategory(error), error)
        }
        assertEquals(RadarErrorCategory.URL_OR_404, RadarErrorPolicy.repairCategory("HTTP status 410"))
    }
    // KMK <--
}
