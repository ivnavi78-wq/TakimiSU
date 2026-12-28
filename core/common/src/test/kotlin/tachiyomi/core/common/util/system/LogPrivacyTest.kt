package tachiyomi.core.common.util.system

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException

// KMK -->
class LogPrivacyTest {
    @Test
    fun `normal and extreme event summaries remain useful`() {
        for (entry in listOf(
            "HTTP status=404 elapsedMs=45",
            "HTTP status=200 elapsedMs=14 protocol=http/1.1 tls=false",
            "HTTP status=200 elapsedMs=12 protocol=h2 tls=true",
            "HTTP failure=timeout elapsedMs=30001",
            "Restore failed at library [io]",
            "Updated count=450000 elapsedMs=54321",
        )) {
            assertEquals(entry, LogPrivacy.message(entry))
        }
    }

    @Test
    fun `drop sensitive entries in full before log chunking`() {
        for (entry in listOf(
            "GET https://fixture.invalid/title/42?query=private",
            "callback?code=012345", "LOG /account/profile", "redirect%3Fq%3Dvalue",
            "Authorization: Basic example", "Bearer abc", "bEaReR secret", "SESSION_ID: 321",
            "Set-Cookie: abc", "X-Api-Key: credential", "refreshToken: abc",
            "deviceId: 123", "fault user@example.invalid", "payload={\"key\": 42}",
            "first\nprivate", "private\rnext", "HTTP failure=dns elapsedMs=123 private=value",
            "a".repeat(4096), "anything=private", "event key = hidden",
        )) {
            assertEquals(LogPrivacy.OMITTED, LogPrivacy.message(entry))
        }
        assertEquals("TakimiSU", LogPrivacy.tag("https://fixture.invalid"))
        assertEquals("Reader", LogPrivacy.tag("Reader"))
    }

    @Test
    fun `categorizing errors never renders their text or cause`() {
        val error = object : IOException() {
            override val message: String get() = error("must not read")
        }
        assertEquals("io", LogPrivacy.failure(error))
        assertEquals("state", LogPrivacy.failure(IllegalStateException("private", error)))
    }
}
// KMK <--
