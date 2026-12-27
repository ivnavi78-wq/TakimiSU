package eu.kanade.tachiyomi.data.backup.restore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class RestorePreferencePlanTest {
    @Test
    fun `revert changes left in memory after a failed disk commit`() {
        val before = mapOf("rating" to 4, "unchanged" to true, "pins" to setOf("14"))
        val plan = RestorePreferencePlan(before)
        val writes = mapOf("rating" to 7, "unchanged" to true, "pins" to setOf("14", "20"), "note" to "restored")
        writes.forEach { (key, value) -> assertTrue(plan.stage(key, value)) }
        assertTrue(plan.rollbackValues(before).isEmpty())
        assertEquals(
            mapOf("rating" to 4, "pins" to setOf("14"), "note" to null),
            plan.rollbackValues(before + writes),
        )
    }

    @Test
    fun `edits and deletions made after the failed write survive rollback`() {
        val plan = RestorePreferencePlan(mapOf("note" to "old", "rating" to 3, "pins" to setOf("11")))
        assertTrue(plan.stage("note", "restored"))
        assertTrue(plan.stage("rating", 9))
        assertTrue(plan.stage("pins", setOf("31")))
        val current = mapOf("note" to "later", "rating" to 9, "unrelated" to 1L)
        assertEquals(mapOf("rating" to 3), plan.rollbackValues(current))
    }

    @Test
    fun `refuse stale batches without blocking unrelated user settings`() {
        val before = mapOf("one" to "a")
        val plan = RestorePreferencePlan(before)
        assertTrue(plan.stage("one", "b"))
        assertTrue(plan.stage("new", 4L))
        assertTrue(plan.canCommit(before + ("other" to "updated")))
        assertFalse(plan.canCommit(before + ("new" to 9L)))
        assertFalse(plan.canCommit(before + ("one" to "updated")))
        assertFalse(plan.canCommit(emptyMap<String, String>()))
    }

    @Test
    fun `reject duplicate keys and type confusion without mutating previous values`() {
        val plan = RestorePreferencePlan(mapOf("name" to "existing", "ratings" to setOf(42)))
        assertFalse(plan.stage("name", 33))
        assertFalse(plan.stage("ratings", setOf("42")))
        assertFalse(plan.stage("new", setOf(5)))
        assertTrue(plan.stage("name", "A"))
        assertFalse(plan.stage("name", "B"))
        assertEquals(mapOf("name" to "existing"), plan.rollbackValues(mapOf("name" to "A")))
    }
}
// KMK <--
