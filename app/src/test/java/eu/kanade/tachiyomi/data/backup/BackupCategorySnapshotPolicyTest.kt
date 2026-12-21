package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupCategorySnapshotPolicyTest {
    // KMK -->
    @Test
    fun `category preferences reject conflicting or absent legacy ids in either order`() {
        val rows = listOf(
            category(id = 0),
            category("first", id = 10),
            category("second", id = 10),
            category("safe", id = 20),
            category("safe", id = 20),
            category(" ", id = 21),
        )
        for (input in listOf(rows, rows.reversed())) {
            val owners = BackupCategorySnapshotPolicy.preferenceOwners(input)
            assertEquals(mapOf("20" to "safe"), owners.mapValues { it.value.name })
        }
        assertEquals(0, BackupCategorySnapshotPolicy.preferenceOwners(emptyList()).size)
    }
    // KMK <--

    private fun category(name: String = "fixture", order: Long = 1L, id: Long = 7L) =
        BackupCategory(name = name, order = order, id = id)

    private fun manga(vararg categories: Long) = BackupManga(source = 1, url = "/fixture", categories = categories.toList())

    @Test
    fun `stamp captures mutable fields without depending on list order`() {
        val a = category()
        val b = category("other", 2, 8)
        val expected = BackupCategorySnapshotPolicy.stamp(listOf(a, b))
        assertEquals(expected, BackupCategorySnapshotPolicy.stamp(listOf(b, a)))
        a.hidden = true
        assertNotEquals(expected, BackupCategorySnapshotPolicy.stamp(listOf(a, b)))
    }

    @Test
    fun `exact duplicates collapse and ambiguous definitions fail`() {
        assertEquals(1, BackupCategorySnapshotPolicy.distinctDefinitions(listOf(category(), category())).size)
        assertThrows(IllegalStateException::class.java) {
            BackupCategorySnapshotPolicy.distinctDefinitions(listOf(category(), category(order = 2)))
        }
    }

    @Test
    fun `links must resolve uniquely and implicit default remains compatible`() {
        BackupCategorySnapshotPolicy.validateLinks(listOf(category()), listOf(manga(1, -1)))
        BackupCategorySnapshotPolicy.validateLinks(emptyList(), listOf(manga(-1)))
        assertThrows(IllegalStateException::class.java) {
            BackupCategorySnapshotPolicy.validateLinks(listOf(category()), listOf(manga(2)))
        }
        assertThrows(IllegalStateException::class.java) {
            BackupCategorySnapshotPolicy.validateLinks(listOf(category(), category("other", 1, 8)), listOf(manga(1)))
        }
    }

    @Test
    fun `cancellation propagates before mutation`() {
        assertThrows(CancellationException::class.java) {
            BackupCategorySnapshotPolicy.validateLinks(listOf(category()), listOf(manga(1))) {
                throw CancellationException("fixture")
            }
        }
    }
}
