package eu.kanade.tachiyomi.network.interceptor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant

class HostCooldownInterceptorTest {
    private val now = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()

    @Test
    fun `retry after accepts seconds and HTTP date`() {
        assertEquals(120_000L, HostCooldownInterceptor.parseRetryAfterMillis(" 120 ", now))
        assertEquals(120_000L, HostCooldownInterceptor.parseRetryAfterMillis("Wed, 1 Jan 2025 00:02:00 GMT", now))
        assertEquals(0L, HostCooldownInterceptor.parseRetryAfterMillis("Tue, 31 Dec 2024 23:59:00 GMT", now))
    }

    @Test
    fun `invalid and huge values do not wrap into negative durations`() {
        assertNull(HostCooldownInterceptor.parseRetryAfterMillis("-1", now))
        assertNull(HostCooldownInterceptor.parseRetryAfterMillis("invalid", now))
        assertNull(HostCooldownInterceptor.parseRetryAfterMillis(null, now))
        assertEquals(Long.MAX_VALUE / 4, HostCooldownInterceptor.parseRetryAfterMillis("999999999999999999999999", now))
    }

    @Test
    fun `cooldown follows response status and minimum rate limit delay`() {
        assertEquals(60_000L, HostCooldownInterceptor.cooldownDurationMillis(429, null, now))
        assertEquals(60_000L, HostCooldownInterceptor.cooldownDurationMillis(429, "1", now))
        assertEquals(120_000L, HostCooldownInterceptor.cooldownDurationMillis(429, "120", now))
        assertEquals(120_000L, HostCooldownInterceptor.cooldownDurationMillis(503, "120", now))
        assertEquals(0L, HostCooldownInterceptor.cooldownDurationMillis(503, null, now))
        assertEquals(0L, HostCooldownInterceptor.cooldownDurationMillis(200, "120", now))
    }

    @Test
    fun `cooldown exception message does not contain host identity`() {
        val error = HostCooldownException("private.example", 429, 60_000L)
        assertFalse(error.message.orEmpty().contains("private.example"))
    }
}
