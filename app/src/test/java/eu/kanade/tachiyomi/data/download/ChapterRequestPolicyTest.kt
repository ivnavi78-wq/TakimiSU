package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.ChapterRequestPolicy.Retry
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException

// KMK -->
class ChapterRequestPolicyTest {
    private fun retry(error: Exception, elapsedMs: Long = 100, refresh: Boolean = true) =
        ChapterRequestPolicy.imageRetry(SourceFailureSignal.from(error), elapsedMs, refresh)

    @Test
    fun `slow failures cannot multiply a socket timeout by the automatic retry count`() {
        val timeout = IOException("wrapper", SocketTimeoutException("timeout"))
        assertEquals(Retry.REPEAT, retry(timeout, 400))
        assertEquals(Retry.STOP, retry(timeout, 30_000))
        assertEquals(Retry.STOP, retry(IOException("connection reset"), 30_200))
        assertEquals(Retry.REPEAT, retry(IOException("item 429 failed")))
    }

    @Test
    fun `only a plain expired CDN address can be refreshed once`() {
        for (code in listOf(404, 410)) {
            val missing = IOException("HTTP error $code")
            assertEquals(Retry.REFRESH_URL, retry(missing))
            assertEquals(Retry.STOP, retry(missing, refresh = false))
        }
        for (message in listOf("HTTP 404 login required", "HTTP 404 captcha required", "HTTP 429", "HTTP 451", "HTTP 403", "HTTP 401")) {
            assertEquals(Retry.STOP, retry(IOException(message)), message)
        }
        assertEquals(Retry.STOP, retry(SourceRateLimiter.SourceCooldownException(1L, 90_000L)))
    }

    @Test
    fun `chapter failure codes omit provider text and distinguish cancellation from a timeout`() {
        val outer = IOException("https://private.invalid/secret/429", SocketTimeoutException("private"))
        assertEquals("socket_timeout", ChapterRequestPolicy.reason(outer))
        assertEquals("http_404_login_hint", ChapterRequestPolicy.reason(IOException("HTTP 404 login required")))
        assertEquals("cancelled", ChapterRequestPolicy.reason(CancellationException("private")))
    }
}
// KMK <--
