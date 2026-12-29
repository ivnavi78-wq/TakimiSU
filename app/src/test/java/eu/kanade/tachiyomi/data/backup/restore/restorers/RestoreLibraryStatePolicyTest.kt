package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category

class RestoreLibraryStatePolicyTest {
    @Test
    fun `existing favorite retains local date except for a newer sync event`() {
        assertEquals(100L, RestoreConflictPolicy.restoredDateAdded(true, 100, 20, true, 200, 10, true))
        assertEquals(200L, RestoreConflictPolicy.restoredDateAdded(true, 100, 20, true, 200, 30, true))
        assertEquals(100L, RestoreConflictPolicy.restoredDateAdded(true, 100, 20, true, 200, 30, false))
        assertEquals(100L, RestoreConflictPolicy.restoredDateAdded(true, 100, 20, true, 0, 30, true))
        assertEquals(200L, RestoreConflictPolicy.restoredDateAdded(false, 0, null, true, 200, 30, true))
    }

    @Test
    fun `category mapping must resolve all assignments before replacement`() {
        val backup = listOf(BackupCategory("Fixture", order = 7))
        val local = listOf(Category(3, "Fixture", 2, 0, false))
        // KMK -->
        assertEquals(mapOf(7L to 3L), RestoreConflictPolicy.resolveCategoryIds(listOf(-1L, 7L, 7L), backup, local))
        // KMK <--
        assertThrows(IllegalStateException::class.java) {
            RestoreConflictPolicy.resolveCategoryIds(listOf(7L, 8L), backup, local)
        }
        assertThrows(IllegalStateException::class.java) {
            RestoreConflictPolicy.resolveCategoryIds(listOf(7L), backup, emptyList())
        }
        assertThrows(IllegalStateException::class.java) {
            RestoreConflictPolicy.resolveCategoryIds(listOf(7L), backup, local + local.single().copy(id = 4))
        }
    }
}
