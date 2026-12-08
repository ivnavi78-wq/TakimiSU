package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AndroidCookieJarTest {
    @Test
    fun `cookie header whitespace does not prevent exact name matching`() {
        assertEquals(listOf("cf_clearance"), matchingCookieNames("session=fixture; cf_clearance=fixture; other=fixture", listOf("cf_clearance")))
    }

    @Test
    fun `cookie name matching is case sensitive and exact`() {
        assertEquals(listOf("session"), matchingCookieNames("Session=a; session=b; session_extra=c", listOf("session")))
    }

    @Test
    fun `malformed pairs and duplicate names do not generate deletion requests`() {
        assertEquals(listOf("a", "b"), matchingCookieNames("a=x=y; invalid; =empty; a=other; b=; ", null))
        assertEquals(emptyList<String>(), matchingCookieNames("a=fixture", emptyList()))
    }
}
