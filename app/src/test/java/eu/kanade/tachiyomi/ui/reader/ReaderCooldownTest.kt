package eu.kanade.tachiyomi.ui.reader

import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ReaderCooldownTest {
    @Test
    fun `source cooldown is recognized through a wrapper`() {
        val cooldown = SourceRateLimiter.SourceCooldownException(1L, 60_000L)
        assertSame(cooldown, IllegalStateException("wrapper", cooldown).readerCooldown())
    }

    @Test
    fun `host cooldown is recognized without treating it as a broken chapter`() {
        val cooldown = HostCooldownException("example.invalid", 429, 60_000L)
        assertSame(cooldown, java.io.IOException("wrapper", cooldown).readerCooldown())
    }

    @Test
    fun `ordinary errors are not mistaken for typed cooldowns`() {
        assertNull(java.io.IOException("Not found").readerCooldown())
        assertNull(IllegalStateException("cooling down").readerCooldown())
    }
}
