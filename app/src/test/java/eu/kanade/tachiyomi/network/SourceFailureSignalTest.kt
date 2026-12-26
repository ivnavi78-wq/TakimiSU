package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceFailureSignalTest {
    // KMK -->
    @Test
    fun `call deadline and network read timeout stay distinct from unrelated interruptions`() {
        val call = IllegalStateException("wrapped", java.io.InterruptedIOException("timeout"))
        assertEquals("call_timeout", SourceFailureSignal.remoteReason(call))
        assertEquals("timeout", SourceFailureSignal.failureKind(call))
        assertEquals("socket_timeout", SourceFailureSignal.remoteReason(java.net.SocketTimeoutException()))
        assertEquals("io", SourceFailureSignal.failureKind(java.io.InterruptedIOException("interrupted")))
        assertEquals("http_404_login_hint", SourceFailureSignal.remoteReason(Exception("HTTP error 404. Для просмотра контента необходима авторизация через WebView")))
    }
    // KMK <--

    @Test
    fun `arbitrary numeric identifier is not HTTP status`() {
        val signal = SourceFailureSignal.from(IllegalStateException("Failed to parse item 403"))
        assertNull(signal.httpCode)
        assertNull(signal.protectionCode)
        assertFalse(signal.sourceWideAccessDenied)
    }

    // KMK -->
    @Test
    fun `authentication failures stop retry but do not require source wide denial`() {
        for (message in listOf("HTTP error 401", "HTTP error 403: login required", "Please sign in")) {
            val signal = SourceFailureSignal.from(IllegalStateException(message))
            assertTrue(signal.authentication)
            assertFalse(signal.notFoundWithLoginHint)
            assertTrue(signal.stopImmediateRetry)
            assertFalse(signal.sourceWideAccessDenied)
            assertNull(signal.protectionCode)
        }
    }

    @Test
    fun `404 login hint blocks retry without confirming a login requirement`() {
        val signal = SourceFailureSignal.from(IllegalStateException("HTTP error 404. Необходима авторизация через WebView"))
        assertTrue(signal.notFoundWithLoginHint)
        assertTrue(signal.stopImmediateRetry)
        assertFalse(signal.sourceWideAccessDenied)
        assertNull(signal.protectionCode)
    }
    // KMK <--

    @Test
    fun `auth diagnostics distinguish actual status from extension messages and parser failures`() {
        assertEquals("http_401", SourceFailureSignal.from(IllegalStateException("HTTP 401")).authenticationReason)
        assertEquals("http_403", SourceFailureSignal.from(IllegalStateException("HTTP 403: Login required")).authenticationReason)
        assertEquals("http_404", SourceFailureSignal.from(IllegalStateException("HTTP 404. Необходима авторизация через WebView")).authenticationReason)
        assertEquals("extension_message", SourceFailureSignal.from(IllegalStateException("Please log in")).authenticationReason)
        assertNull(SourceFailureSignal.from(IllegalStateException("Failed to parse authentication settings")).authenticationReason)
        assertNull(SourceFailureSignal.from(IllegalStateException("HTTP 503: authentication service unavailable")).authenticationReason)
    }

    @Test
    fun `generic forbidden is title local but an actual challenge keeps protection`() {
        val forbidden = SourceFailureSignal.from(IllegalStateException("HTTP error 403"))
        assertFalse(forbidden.sourceWideAccessDenied)
        assertNull(forbidden.protectionCode)
        assertTrue(forbidden.stopImmediateRetry)

        val challenge = SourceFailureSignal.from(IllegalStateException("Cloudflare challenge failed"))
        assertTrue(challenge.sourceWideAccessDenied)
        assertEquals(403, challenge.protectionCode)
        assertTrue(challenge.stopImmediateRetry)
    }

    @Test
    fun `wrapped rate limit takes precedence over login message`() {
        val signal = SourceFailureSignal.from(IllegalStateException("login required", java.io.IOException("HTTP error 429")))
        assertTrue(signal.rateLimited)
        assertEquals(429, signal.protectionCode)
    }

    @Test
    fun `deferred host and source requests do not extend existing penalties`() {
        for (error in listOf(HostCooldownException("example.invalid", 429, 1000L), SourceRateLimiter.SourceCooldownException(1L, 1000L))) {
            val signal = SourceFailureSignal.from(java.io.IOException("wrapper", error))
            assertTrue(signal.deferred)
            assertTrue(signal.stopImmediateRetry)
            assertNull(signal.protectionCode)
        }
    }

    @Test
    fun `urls and parser messages are not proof of source wide protection`() {
        for (message in listOf(
            "Failed to parse https://example.invalid/cloudflare/captcha",
            "Missing manga captcha chapter",
            "Failed to parse rate limit settings",
        )) {
            val signal = SourceFailureSignal.from(IllegalStateException(message))
            assertFalse(signal.challenge)
            assertFalse(signal.rateLimited)
            assertNull(signal.protectionCode)
        }
        assertTrue(SourceFailureSignal.from(IllegalStateException("Captcha required")).challenge)
        assertTrue(SourceFailureSignal.from(IllegalStateException("Rate limit exceeded")).rateLimited)
    }

    @Test
    fun `restricted content is not a source wide restriction`() {
        val signal = SourceFailureSignal.from(IllegalStateException("HTTP error 451"))
        assertTrue(signal.stopImmediateRetry)
        assertFalse(signal.sourceWideAccessDenied)
        assertNull(signal.protectionCode)
    }

    // KMK -->
    @Test
    fun `the persisted journal keeps wrapped login failures out of URL repairs without exposing the cause`() {
        val causes = mapOf(
            "Please sign in at https://private.invalid/session" to eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT,
            "HTTP 401" to eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.Kind.AUTH_REQUIRED,
        )
        for ((cause, expected) in causes) {
            val error = IllegalStateException("HTTP 404", java.io.IOException(cause))
            val signal = SourceFailureSignal.from(error)
            assertEquals(expected == eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT, signal.notFoundWithLoginHint)
            if (!signal.notFoundWithLoginHint) assertTrue(signal.authentication)
            val message = checkNotNull(signal.journalMessage(error.message) { "Требуется вход на сайт источника" })
            assertFalse(message.contains("private.invalid"))
            assertEquals(expected, eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.classify(message))
        }
        val limited = SourceFailureSignal.from(IllegalStateException("HTTP 404", java.io.IOException("HTTP 429")))
        assertTrue(limited.rateLimited)
        assertFalse(limited.authentication)
        assertFalse(limited.notFoundWithLoginHint)
        val plain = SourceFailureSignal.from(IllegalStateException("HTTP 404"))
        assertFalse(plain.notFoundWithLoginHint)
        assertEquals("HTTP 404", plain.journalMessage("HTTP 404") { error("not a login") })
    }

    @Test
    fun `an outer missing page hint cannot hide a confirmed 401 from the journal`() {
        val error = IllegalStateException("HTTP 404. Please sign in", java.io.IOException("HTTP 401 at https://private.invalid/session"))
        val signal = SourceFailureSignal.from(error)
        assertTrue(signal.authentication)
        assertFalse(signal.notFoundWithLoginHint)
        val message = checkNotNull(signal.journalMessage(error.message) { "Требуется вход на сайт источника" })
        assertFalse(message.contains("private.invalid"))
        assertEquals("http_401", SourceFailureSignal.journalReason(message))
        assertEquals(
            eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.Kind.AUTH_REQUIRED,
            eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy.classify(message),
        )
    }

    @Test
    fun `explicit extension URL failures have a stable diagnostic code`() {
        val error = IllegalStateException("extension", Exception("Серия сохранена со старого API/URL"))
        assertEquals("url_changed", SourceFailureSignal.failureKind(error))
        assertEquals("url_changed", SourceFailureSignal.failureKind(Exception("Old API/URL")))
        assertEquals("legacy_api", SourceFailureSignal.journalReason("Old API/URL"))
        assertEquals("http_404_login_hint", SourceFailureSignal.journalReason("HTTP 404, login required. Old API/URL"))
        assertEquals("other", SourceFailureSignal.failureKind(Exception("Failed to parse item 404")))
        assertEquals("other", SourceFailureSignal.failureKind(Exception("https://example.invalid/manga-not-found")))
        assertEquals("timeout", SourceFailureSignal.failureKind(IllegalStateException("Title not found", java.net.SocketTimeoutException())))
    }

    @Test
    fun `repeated title auth failures do not pause unrelated titles for any priority`() {
        val source = -928711L
        for (priority in SourceRequestPriority.entries) {
            repeat(6) {
                val error = IllegalStateException(if (it % 2 == 0) "HTTP 401" else "HTTP 404 login required")
                val signal = SourceFailureSignal.from(error)
                check(signal.stopImmediateRetry)
                SourceRateLimiter.onRequestFailure(source, signal, priority)
                check(SourceRateLimiter.activeCooldownReason(source) == null)
                check(!SourceRateLimiter.hasActiveBackoff(source))
            }
        }
    }
    // KMK <--
}
