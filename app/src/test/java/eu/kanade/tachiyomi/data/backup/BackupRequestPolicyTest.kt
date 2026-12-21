package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.BackupRequestPolicy
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupRequestPolicyTest {
    // KMK -->
    @Test
    fun `worker option masks preserve independent sections including saved searches and private preferences`() {
        for (mask in 0 until (1 shl 12)) {
            val raw = BooleanArray(12) { mask and (1 shl it) != 0 }
            val request = BackupOptions.fromBooleanArray(raw)
            assertArrayEquals(raw, request.asBooleanArray())
            val selected = listOf(0, 1, 6, 7, 8, 11).any { raw[it] }
            assertEquals(selected, request.canCreate())
            if (selected) {
                assertEquals(request, BackupRequestPolicy.options(false, "content://fixture/empty", raw))
            } else {
                assertThrows(IllegalArgumentException::class.java) {
                    BackupRequestPolicy.options(false, "content://fixture/empty", raw)
                }
            }
        }
        for (mask in 0 until (1 shl 6)) {
            val raw = BooleanArray(6) { mask and (1 shl it) != 0 }
            val request = RestoreOptions.fromBooleanArray(raw)
            assertArrayEquals(raw, request.asBooleanArray())
            assertEquals(mask != 0, request.canRestore())
        }
        for (length in listOf(0, 5, 7, 11, 13)) {
            val malformed = BooleanArray(length) { true }
            assertThrows(IllegalArgumentException::class.java) { RestoreOptions.fromBooleanArray(malformed) }
            assertThrows(IllegalArgumentException::class.java) { BackupOptions.fromBooleanArray(malformed) }
        }
    }
    // KMK <--

    @Test
    fun `scheduled default stays nonprivate and explicit manual selection round trips`() {
        assertFalse(BackupRequestPolicy.options(true, null, null).privateSettings)
        val selected = BackupOptions(libraryEntries = false, categories = false, privateSettings = true)
        assertEquals(selected, BackupRequestPolicy.options(false, "content://fixture/new", selected.asBooleanArray()))
    }

    @Test
    fun `manual destination and options are mandatory`() {
        val options = BackupOptions().asBooleanArray()
        assertThrows(IllegalArgumentException::class.java) { BackupRequestPolicy.options(false, null, options) }
        assertThrows(IllegalArgumentException::class.java) { BackupRequestPolicy.options(false, " ", options) }
        assertThrows(IllegalArgumentException::class.java) { BackupRequestPolicy.options(false, "content://fixture/new", null) }
    }

    @Test
    fun `invalid or unselected sections fail without using defaults`() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupRequestPolicy.options(false, "content://fixture/new", BooleanArray(12))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupRequestPolicy.options(true, null, BooleanArray(11))
        }
    }

    @Test
    fun `automatic request cannot export private settings`() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupRequestPolicy.options(true, null, BackupOptions(privateSettings = true).asBooleanArray())
        }
    }
}
