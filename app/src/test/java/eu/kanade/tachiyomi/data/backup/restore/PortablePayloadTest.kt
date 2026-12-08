package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PortablePayloadTest {
    private val key = TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY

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
