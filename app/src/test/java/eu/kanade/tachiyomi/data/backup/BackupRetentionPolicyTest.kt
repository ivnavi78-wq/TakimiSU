package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupRetentionPolicy
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupRetentionPolicyTest {
    // KMK -->
    @Test
    fun `ignore missing publication aliases and duplicate names when a provider relists the directory`() {
        val current = BackupRetentionPolicy.Document("current", "new", 200, 20)
        val old = BackupRetentionPolicy.Document("old", "prior", 100, 10)
        fun list(vararg rows: BackupRetentionPolicy.Document) = BackupRetentionPolicy.candidates(rows.asList(), current.id)
        assertEquals(listOf(old), list(current, old))
        assertEquals(emptyList<BackupRetentionPolicy.Document>(), list(old))
        assertEquals(emptyList<BackupRetentionPolicy.Document>(), list(current, old, old.copy(id = current.id, name = "alias")))
        assertEquals(emptyList<BackupRetentionPolicy.Document>(), list(current, old, old.copy(id = "duplicate")))
        assertEquals(emptyList<BackupRetentionPolicy.Document>(), list(current.copy(bytes = 0), old))
    }

    @Test
    fun `unknown and newer timestamps cannot displace older verified archives`() {
        val current = BackupRetentionPolicy.Document("0", "f", 100, 12)
        val others = listOf(1L, 0L, 500L, 100L, 100L).mapIndexed { i, age ->
            current.copy(id = "id$i", name = "f$i", modified = age)
        }
        val result = BackupRetentionPolicy.candidates(others + current, current.id)
        assertEquals(listOf("f4", "f3", "f0"), result.map { it.name })
    }

    @Test
    fun `external writer replacing a survivor or a removal invalidates the entire plan`() {
        val files = (1..5).map { BackupRetentionPolicy.Document("id$it", "file$it", it.toLong(), 100) }
        fun run(changed: String?): List<String> {
            var pass = 0
            val removed = mutableListOf<String>()
            BackupRetentionPolicy.rotate(
                current = "id5",
                keepExisting = 3,
                inventory = {
                    ++pass
                    files.associate { row ->
                        val observed = if (pass > 1 && row.id == changed) row.copy(bytes = 101) else row
                        observed to "${observed.id}-$pass"
                    }
                },
                checkCancelled = {},
                isValid = { true },
                remove = { _, file -> removed.add(file) },
            )
            return removed
        }
        for (file in files) assertEquals(emptyList<String>(), run(file.id))
        assertEquals(listOf("id1-2"), run(null))
    }

    @Test
    fun `refresh the whole directory before every deletion and skip corrupt or unrelated victims`() {
        val files = (1..9).map { BackupRetentionPolicy.Document("id$it", "file$it", it.toLong(), 100) }
        fun run(changed: Int?, deletionSucceeds: Boolean = true): List<String> {
            var pass = 0
            val removed = mutableListOf<String>()
            BackupRetentionPolicy.rotate(
                current = "id9",
                keepExisting = 3,
                inventory = {
                    ++pass
                    files.filter { it.id !in removed }.associate { row ->
                        val observed = if (pass > 2 && row.id == "id$changed") row.copy(bytes = 101) else row
                        observed to observed.id
                    }
                },
                checkCancelled = {},
                isValid = { it !in setOf("id4", "id3") },
                remove = { _, file -> removed.add(file) && deletionSucceeds },
            )
            return removed
        }
        assertEquals(listOf("id5", "id2", "id1"), run(null))
        assertEquals(listOf("id5"), run(null, deletionSucceeds = false))
        for (changed in listOf(9, 8, 2, 1)) assertEquals(listOf("id5"), run(changed))
    }

    @Test
    fun `a same-size replacement of any retained copy invalidates a pending removal`() {
        val files = (1..5).map {
            val stamp = BackupRetentionPolicy.Identity(1, it.toLong(), 100, 123, 456, 234, 567)
            BackupRetentionPolicy.Document("id$it", "file$it", it.toLong(), 100, stamp)
        }
        for (victim in files) {
            var pass = 0
            BackupRetentionPolicy.rotate(
                current = "id5",
                keepExisting = 3,
                inventory = {
                    ++pass
                    files.associate { row ->
                        val observed = if (pass > 1 && victim == row) {
                            row.copy(identity = checkNotNull(row.identity).copy(inode = 99))
                        } else {
                            row
                        }
                        observed to observed.id
                    }
                },
                checkCancelled = {},
                isValid = { true },
                remove = { _, _ -> error("Replacement of ${victim.id} was missed") },
            )
            assertEquals(2, pass)
        }
    }

    @Test
    fun `same name size and mtime cannot authorize unlink after a swap or an ambiguous rename`() {
        val source = BackupRetentionPolicy.Identity(1, 42, 80, 123, 456, 234, 567)
        val moved = source.copy(changedSeconds = 245)
        fun run(
            original: BackupRetentionPolicy.Identity? = source,
            isolated: BackupRetentionPolicy.Identity? = moved,
            renamed: String? = "isolated",
        ): List<String> {
            val deleted = mutableListOf<String>()
            BackupRetentionPolicy.removeIfUnchanged(
                original = "old",
                expected = source,
                checkCancelled = {},
                identity = { if (it == "old") original else isolated },
                detach = { renamed },
                delete = deleted::add,
            )
            return deleted
        }
        assertEquals(listOf("isolated"), run())
        assertEquals(emptyList<String>(), run(original = source.copy(changedNanos = 999)))
        assertEquals(emptyList<String>(), run(original = null))
        assertEquals(emptyList<String>(), run(renamed = null))
        assertEquals(emptyList<String>(), run(renamed = "old"))
        assertEquals(emptyList<String>(), run(isolated = null))
        assertEquals(emptyList<String>(), run(isolated = moved.copy(inode = 43)))
        assertEquals(emptyList<String>(), run(isolated = moved.copy(device = 2)))
        assertEquals(emptyList<String>(), run(isolated = moved.copy(modifiedNanos = 999)))
    }

    @Test
    fun `cancellation after detach preserves the recovery file`() {
        val source = BackupRetentionPolicy.Identity(1, 42, 80, 123, 456, 234, 567)
        var detached = false
        assertThrows(CancellationException::class.java) {
            BackupRetentionPolicy.removeIfUnchanged(
                original = "old",
                expected = source,
                checkCancelled = { if (detached) throw CancellationException("fixture") },
                identity = { source },
                detach = {
                    detached = true
                    "recoverable"
                },
                delete = { error("Cancellation must leave the file intact") },
            )
        }
    }
    // KMK <--

    @Test
    fun `ordinary rotation retains three verified previous copies`() {
        assertEquals(listOf(2, 1), BackupRetentionPolicy.removable(listOf(5, 4, 3, 2, 1), 3) { true })
    }

    @Test
    fun `corrupt newest copies do not displace verified older backups`() {
        val candidates = listOf(7, 6, 5, 4, 3, 2, 1)
        assertEquals(listOf(2, 1), BackupRetentionPolicy.removable(candidates, 3) { it !in setOf(7, 5) })
        assertEquals(emptyList<Int>(), BackupRetentionPolicy.removable(candidates, 3) { it in setOf(6, 3) })
    }

    @Test
    fun `no validation work when already within retention`() {
        assertEquals(emptyList<Int>(), BackupRetentionPolicy.removable(listOf(3, 2, 1), 3) { error("Unexpected validation") })
    }

    @Test
    fun `validation is bounded and insufficient evidence leaves files untouched`() {
        var inspected = 0
        assertEquals(
            emptyList<Int>(),
            BackupRetentionPolicy.removable((1..100).toList(), 3, maxInspections = 12) {
                inspected++
                false
            },
        )
        assertEquals(12, inspected)
    }

    @Test
    fun `cancellation cannot produce a pruning plan`() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            BackupRetentionPolicy.removable(listOf(4, 3, 2, 1), 3, checkCancelled = {
                if (++checks > 3) throw CancellationException("fixture")
            }) { true }
        }
    }
}
