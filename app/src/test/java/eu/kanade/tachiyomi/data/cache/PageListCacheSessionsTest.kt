package eu.kanade.tachiyomi.data.cache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PageListCacheSessionsTest {
    @Test
    fun `older loader cannot overwrite newer page list`() {
        val sessions = PageListCacheSessions<String>()
        val old = sessions.begin("chapter")
        val newer = sessions.begin("chapter")
        val writes = mutableListOf<String>()
        assertFalse(sessions.finish(old) { writes.add("old") })
        assertTrue(sessions.finish(newer) { writes.add("new") })
        assertFalse(sessions.finish(old) { writes.add("old again") })
        assertEquals(listOf("new"), writes)
    }

    @Test
    fun `different chapters have independent ownership`() {
        val sessions = PageListCacheSessions<String>()
        val first = sessions.begin("one")
        val second = sessions.begin("two")
        assertTrue(sessions.finish(second))
        assertTrue(sessions.finish(first))
        assertFalse(sessions.finish(first))
    }

    @Test
    fun `abandoned newer load never resurrects an older writer`() {
        val sessions = PageListCacheSessions<String>()
        val old = sessions.begin("chapter")
        val newer = sessions.begin("chapter")
        assertTrue(sessions.finish(newer))
        assertFalse(sessions.finish(old) { error("Stale write") })
    }

    @Test
    fun `write exception retires session and allows new owner`() {
        val sessions = PageListCacheSessions<String>()
        val old = sessions.begin("chapter")
        assertThrows(IllegalStateException::class.java) {
            sessions.finish(old) { error("Fixture write failure") }
        }
        assertFalse(sessions.finish(old))
        assertTrue(sessions.finish(sessions.begin("chapter")))
    }

    // KMK -->
    @Test
    fun `clear retires existing page lists but allows a new reader to cache the chapter`() {
        val sessions = PageListCacheSessions<Int>()
        val old = (0 until 128).map(sessions::begin)
        sessions.invalidateAll()
        val current = sessions.begin(41)
        old.forEach { assertFalse(sessions.finish(it) { error("Cache repopulated after clear") }) }
        assertTrue(sessions.finish(current))
    }
    // KMK <--
}
