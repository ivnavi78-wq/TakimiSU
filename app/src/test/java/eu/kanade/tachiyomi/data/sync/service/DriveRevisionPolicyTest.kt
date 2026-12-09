package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DriveRevisionPolicyTest {
    @Test
    fun `existing remote file cannot be replaced without strong validator`() {
        assertEquals("\"fixture\"", DriveRevisionPolicy.requireWriteValidator("\"fixture\""))
        for (value in listOf(null, "", "*", "W/\"fixture\"")) {
            assertThrows(IllegalStateException::class.java) { DriveRevisionPolicy.requireWriteValidator(value) }
        }
    }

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
    fun `pagination terminates normally and rejects repeated tokens`() {
        val seen = mutableSetOf<String>()
        DriveRevisionPolicy.recordNextPageToken(seen, "page-a")
        DriveRevisionPolicy.recordNextPageToken(seen, "page-b")
        DriveRevisionPolicy.recordNextPageToken(seen, null)
        DriveRevisionPolicy.recordNextPageToken(seen, "")
        assertEquals(setOf("page-a", "page-b"), seen)
        assertThrows(IllegalStateException::class.java) {
            DriveRevisionPolicy.recordNextPageToken(seen, "page-a")
        }
    }

    @Test
    fun `single strong validator rejects duplicate headers wildcard and lists`() {
        val tag = "\"fixture\""
        assertEquals(tag, DriveRevisionPolicy.singleStrongEtag(listOf(tag)))
        assertEquals("\"a,b\"", DriveRevisionPolicy.singleStrongEtag(listOf("\"a,b\"")))
        assertNull(DriveRevisionPolicy.singleStrongEtag(emptyList()))
        assertNull(DriveRevisionPolicy.singleStrongEtag(listOf(tag, tag)))
        assertNull(DriveRevisionPolicy.singleStrongEtag(listOf(tag, "\"other\"")))
        assertNull(DriveRevisionPolicy.singleStrongEtag(listOf("*")))
        assertNull(DriveRevisionPolicy.singleStrongEtag(listOf("\"a\", \"b\"")))
        assertNull(DriveRevisionPolicy.singleStrongEtag(listOf("W/$tag")))
    }

    @Test
    fun `only syntactically strong quoted ETags are accepted`() {
        assertTrue(DriveRevisionPolicy.isStrongEtag("\"fixture\""))
        for (invalid in listOf("", "fixture", "W/\"fixture\"", "*", "\"a b\"", "\"a\n\"")) {
            assertFalse(DriveRevisionPolicy.isStrongEtag(invalid))
        }
    }
}
