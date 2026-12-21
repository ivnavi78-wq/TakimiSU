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
            return BackupRetentionPolicy.verifiedRemovals(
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
            )
        }
        for (file in files) assertEquals(emptyList<String>(), run(file.id))
        assertEquals(listOf("id1-2"), run(null))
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
