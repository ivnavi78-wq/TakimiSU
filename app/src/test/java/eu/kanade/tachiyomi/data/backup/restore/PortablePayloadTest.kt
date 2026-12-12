package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.previewFrozenOmissions
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PortablePayloadTest {
    private val key = TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY

    // KMK -->
    @Test
    fun `preview distinguishes fifteen omissions from old backups and damaged optional data`() {
        fun entry(value: String) = BackupPreference(key, StringPreferenceValue(value))
        val partial = entry("""{"prefs":{"ints":{"unconfirmedFrozenCount":2}},"unconfirmedFrozenCount":15}""")
        assertEquals(15, previewFrozenOmissions(listOf(partial)))
        assertEquals(0, previewFrozenOmissions(emptyList()))
        assertEquals(0, previewFrozenOmissions(listOf(entry("""{"schemaVersion":2}"""))))
        assertNull(previewFrozenOmissions(listOf(partial, partial)))
        assertNull(previewFrozenOmissions(listOf(entry("{"))))
        assertNull(previewFrozenOmissions(listOf(entry("""{"unconfirmedFrozenCount":-1}"""))))
        assertNull(previewFrozenOmissions(listOf(entry("""{"app":"Unknown","unconfirmedFrozenCount":15}"""))))
    }

    @Test
    fun `omissions in the file do not create a new error or mask a real failure`() {
        assertEquals("worker_success", restoreOutcome(0, 0))
        assertEquals("restored_partial_backup", restoreOutcome(0, 15))
        assertEquals("worker_failure", restoreOutcome(1, 15))
        assertEquals("worker_failure", restoreOutcome(1, 0))
    }
    // KMK <--

    @Test
    fun `native legacy backup without portable data remains supported`() {
        assertNull(portablePayload(listOf(BackupPreference("reader_orientation", IntPreferenceValue(1)))))
        assertNull(portablePayload(listOf(BackupPreference(key, StringPreferenceValue(" ")))))
    }

    @Test
    fun `portable payload is read directly from selected backup`() {
        val payload = """{"fixture":true}"""
        assertEquals(payload, portablePayload(listOf(BackupPreference(key, StringPreferenceValue(payload)))))
    }

    @Test
    fun `duplicate payload is rejected before writes`() {
        val entry = BackupPreference(key, StringPreferenceValue("fixture"))
        assertThrows(IllegalStateException::class.java) { portablePayload(listOf(entry, entry)) }
    }

    @Test
    fun `wrong value type is rejected before writes`() {
        assertThrows(IllegalStateException::class.java) {
            portablePayload(listOf(BackupPreference(key, IntPreferenceValue(1))))
        }
    }
}
