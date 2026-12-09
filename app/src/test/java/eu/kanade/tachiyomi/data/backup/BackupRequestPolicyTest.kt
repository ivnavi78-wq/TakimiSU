package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.BackupRequestPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BackupRequestPolicyTest {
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
