package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupRetentionPolicy
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupRetentionPolicyTest {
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
