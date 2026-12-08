package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DriveRevisionPolicyTest {
    @Test
    fun `only one remote snapshot is acceptable`() {
        val revision = DriveRevision("fixture", 1)
        assertNull(DriveRevisionPolicy.single(emptyList()))
        assertEquals(revision, DriveRevisionPolicy.single(listOf(revision)))
        assertThrows(IllegalStateException::class.java) {
            DriveRevisionPolicy.single(listOf(revision, DriveRevision("other", 1)))
        }
    }

    @Test
    fun `remote creation deletion replacement or revision change aborts stale sync`() {
        val expected = DriveRevision("fixture", 1)
        DriveRevisionPolicy.requireUnchanged(expected, expected)
        DriveRevisionPolicy.requireUnchanged(null, null)
        for (actual in listOf(null, DriveRevision("fixture", 2), DriveRevision("other", 1))) {
            assertThrows(IllegalStateException::class.java) {
                DriveRevisionPolicy.requireUnchanged(expected, actual)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            DriveRevisionPolicy.requireUnchanged(null, expected)
        }
    }

    @Test
    fun `only syntactically strong quoted ETags are accepted`() {
        assertTrue(DriveRevisionPolicy.isStrongEtag("\"fixture\""))
        for (invalid in listOf("", "fixture", "W/\"fixture\"", "*", "\"a b\"", "\"a\n\"")) {
            assertFalse(DriveRevisionPolicy.isStrongEtag(invalid))
        }
    }
}
