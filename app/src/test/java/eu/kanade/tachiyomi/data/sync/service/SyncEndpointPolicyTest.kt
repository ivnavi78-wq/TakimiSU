package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SyncEndpointPolicyTest {
    @Test
    fun `base path and literal folder names stay on configured origin`() {
        val base = SyncEndpointPolicy.parseBase("https://example.invalid/dav/")
        val result = SyncEndpointPolicy.append(base, SyncEndpointPolicy.folderSegments("My folder/a?b#c") + "backup.proto")
        assertEquals("https://example.invalid/dav/My%20folder/a%3Fb%23c/backup.proto", result.toString())
    }

    @Test
    fun `invalid base components are rejected before credentials are sent`() {
        for (value in listOf(
            "file:///tmp/fixture",
            "https://user:pass@example.invalid/",
            "https://example.invalid/?token=fixture",
            "https://example.invalid/#fragment",
        )) {
            assertThrows(IllegalArgumentException::class.java) { SyncEndpointPolicy.parseBase(value) }
        }
    }

    @Test
    fun `folder traversal and control characters are rejected`() {
        for (value in listOf("a/../b", "./a", "a\\b", "a\nb")) {
            assertThrows(IllegalArgumentException::class.java) { SyncEndpointPolicy.folderSegments(value) }
        }
    }

    @Test
    fun `encoded-looking folder names are treated as literal text`() {
        val base = SyncEndpointPolicy.parseBase("http://example.invalid/")
        val result = SyncEndpointPolicy.append(base, SyncEndpointPolicy.folderSegments("%2e%2e") + "backup.proto")
        assertEquals("http://example.invalid/%252e%252e/backup.proto", result.toString())
    }
}
