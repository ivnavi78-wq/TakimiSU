package eu.kanade.tachiyomi.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

// KMK -->
class MarathonQueueTest {
    private val ids = listOf(10L, 20L, 30L, 40L)

    @Test
    fun `a read or missing next title does not skip later titles`() {
        assertEquals(listOf(30L, 40L, 10L), ids.marathonAfter(20L))
        assertEquals(listOf(10L, 20L, 30L), ids.marathonAfter(40L))
        assertEquals(ids, ids.marathonAfter(99L))
        assertEquals(emptyList<Long>(), listOf(10L).marathonAfter(10L))
        assertEquals(emptyList<Long>(), emptyList<Long>().marathonAfter(10L))
    }

    @Test
    fun `moves reject stale rows and preserve the previous snapshot`() {
        val moved = ids.moveMarathonTitle(30L, -1)
        assertEquals(listOf(10L, 30L, 20L, 40L), moved)
        assertEquals(ids, moved?.moveMarathonTitle(30L, 1))
        assertNull(ids.moveMarathonTitle(10L, -1))
        assertNull(ids.moveMarathonTitle(40L, 1))
        assertNull(ids.moveMarathonTitle(99L, 1))
        assertNull(ids.moveMarathonTitle(20L, 2))
    }

    @Test
    fun `migration retains the source on copy and never duplicates the destination`() {
        assertEquals(ids + 50L, ids.migrateMarathonTitle(20L, 50L, false))
        assertEquals(ids, ids.migrateMarathonTitle(20L, 30L, false))
        assertEquals(listOf(10L, 40L, 30L), ids.migrateMarathonTitle(20L, 40L, true))
        assertEquals(ids, ids.migrateMarathonTitle(99L, 50L, true))
    }
}
// KMK <--
