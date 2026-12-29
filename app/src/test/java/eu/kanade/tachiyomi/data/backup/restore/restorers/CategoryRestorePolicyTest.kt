package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestorePolicy.Identity
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestorePolicy.Plan
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoryRestorePolicy.Update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category

// KMK -->
class CategoryRestorePolicyTest {
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val c = "c".repeat(32)
    private val reading = Category(11, "Reading", 1, 9, true)
    private val later = Category(15, "Later", 2, 7, false)
    private val local = listOf(Category(0, "", -1, 0, false), reading, later)
    private val first = Identity(a, reading.id, 6)
    private val second = Identity(b, later.id, 8)
    private val identities = listOf(first, second)
    private val noChanges = Plan(emptyList(), emptyList(), emptyList())

    private fun shelf(key: String, name: String, revision: Long, order: Long = 1) =
        BackupCategory(name, order, id = 15, syncKey = key, revision = revision)

    @Test
    fun `swap by key keeps both local IDs and replay has no writes`() {
        val incoming = listOf(shelf(a, "Later", 7), shelf(b, "Reading", 9, 2))
        val plan = CategoryRestorePolicy.plan(incoming, emptyList(), true, local, identities)
        assertEquals(Plan(emptyList(), listOf(Update(first, "Later", 7), Update(second, "Reading", 9)), emptyList()), plan)
        val after = listOf(reading.copy(name = "Later"), later.copy(name = "Reading"))
        val revisions = listOf(first.copy(revision = 7), second.copy(revision = 9))
        assertEquals(noChanges, CategoryRestorePolicy.plan(incoming, emptyList(), true, after, revisions))
    }

    @Test
    fun `only newer keyed sync removals can delete a row`() {
        val incoming = listOf(BackupCategoryRemoval(a, 6), BackupCategoryRemoval(b, 9), BackupCategoryRemoval(c, 3))
        assertEquals(noChanges, CategoryRestorePolicy.plan(emptyList(), incoming, false, local, identities))
        val plan = CategoryRestorePolicy.plan(emptyList(), incoming, true, local, identities)
        assertEquals(listOf(Identity(b, later.id, 9), Identity(c, null, 3)), plan.removals)
        val after = listOf(first, Identity(b, null, 9), Identity(c, null, 3))
        assertEquals(noChanges, CategoryRestorePolicy.plan(emptyList(), incoming, true, local - later, after))
    }

    @Test
    fun `rename and replacement can claim names freed in this transaction`() {
        val replacement = shelf(c, "Reading", 1, 2)
        val incoming = listOf(shelf(a, "Later", 7), replacement)
        val plan = CategoryRestorePolicy.plan(incoming, listOf(BackupCategoryRemoval(b, 9)), true, local, identities)
        assertEquals(listOf(Update(first, "Later", 7)), plan.updates)
        assertEquals(listOf(replacement), plan.additions)
        assertEquals(listOf(Identity(b, later.id, 9)), plan.removals)
        assertThrows(IllegalStateException::class.java) {
            CategoryRestorePolicy.plan(incoming, emptyList(), true, local, identities)
        }
    }

    @Test
    fun `an old active snapshot cannot undo a newer deletion but ties keep the active shelf`() {
        val removed = listOf(Identity(c, null, 8))
        val stale = shelf(c, "Other", 7)
        assertThrows(IllegalStateException::class.java) {
            CategoryRestorePolicy.plan(listOf(stale), emptyList(), true, local, removed)
        }
        val active = shelf(c, "Other", 8)
        val tied = CategoryRestorePolicy.plan(listOf(active), emptyList(), true, local, removed)
        assertEquals(listOf(active), tied.additions)
        val manual = CategoryRestorePolicy.plan(listOf(stale), emptyList(), false, local, removed)
        assertEquals(9L, manual.additions.single().revision)
        assertEquals(7L, stale.revision)
    }

    @Test
    fun `manual import does not rename local shelves or attach to a different key with the same name`() {
        val old = shelf(a, "Later", 3)
        val newer = shelf(a, "Different", 8)
        for (source in listOf(old, newer)) {
            assertEquals(noChanges, CategoryRestorePolicy.plan(listOf(source), emptyList(), false, local, identities))
        }
        assertEquals(noChanges, CategoryRestorePolicy.plan(listOf(old), emptyList(), true, local, identities))
        val targets = CategoryTargets(listOf(old), local, mapOf(a to reading.id, b to later.id))
        assertEquals(mapOf(1L to 11L), targets.resolve(listOf(1L)))
        assertEquals(mapOf("later" to "Reading"), targets.portableNames())
        assertThrows(IllegalStateException::class.java) {
            CategoryTargets(listOf(old), local, mapOf(b to later.id)).resolve(listOf(1L))
        }
    }

    @Test
    fun `manual collision reserves incoming names before adding a suffix and replays by key`() {
        val source = shelf(c, "Reading", 5)
        val other = BackupCategory("Reading (2)", 2)
        val incoming = listOf(source, other)
        val plan = CategoryRestorePolicy.plan(incoming, emptyList(), false, local, identities)
        val added = plan.additions.first()
        assertEquals("Reading (3)", added.name)
        assertEquals(6L, added.revision)
        assertEquals(c, added.syncKey)
        assertEquals("Reading", source.name)
        val next = local + added.toCategory(25) + other.toCategory(28)
        val keys = identities + Identity(c, 25, 6)
        assertEquals(noChanges, CategoryRestorePolicy.plan(incoming, emptyList(), false, next, keys))
        val targets = CategoryTargets(incoming, next, mapOf(c to 25L))
        assertEquals(mapOf(1L to 25L, 2L to 28L), targets.resolve(listOf(1L, 2L)))
    }

    @Test
    fun `manual revision overflow and ambiguous legacy aliases fail before writes`() {
        assertThrows(IllegalStateException::class.java) {
            val incoming = listOf(shelf(c, "Reading", Long.MAX_VALUE - 1L))
            CategoryRestorePolicy.plan(incoming, emptyList(), false, local, identities)
        }
        assertThrows(IllegalStateException::class.java) {
            val incoming = listOf(shelf(a, "Old", 2), BackupCategory("Reading", 2))
            CategoryRestorePolicy.plan(incoming, emptyList(), false, local, identities)
        }
    }
}
// KMK <--
