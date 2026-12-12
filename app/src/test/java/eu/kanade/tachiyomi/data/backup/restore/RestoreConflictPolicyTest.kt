package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.data.backup.restore.restorers.RestoreConflictPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class RestoreConflictPolicyTest {
    // KMK -->
    @Test
    fun `a missing date cannot erase release identity during import or exchange`() {
        for (missing in listOf(0L, -1L)) {
            assertEquals(37L, RestoreConflictPolicy.publicationDate(missing, 37))
            assertEquals(37L, RestoreConflictPolicy.publicationDate(37, missing))
        }
        assertEquals(21L, RestoreConflictPolicy.publicationDate(37, 21))
        assertEquals(0L, RestoreConflictPolicy.publicationDate(-1, 0))
    }
    // KMK <--

    @Test
    fun `older or tied incoming favorite cannot undo a recorded removal`() {
        assertTrue(RestoreConflictPolicy.conflictsWithLocalRemoval(false, 20, true, 10))
        assertTrue(RestoreConflictPolicy.conflictsWithLocalRemoval(false, 20, true, 20))
        assertTrue(RestoreConflictPolicy.conflictsWithLocalRemoval(false, 20, true, null))
    }

    @Test
    fun `newer readd and never-favorited cached title remain supported`() {
        assertFalse(RestoreConflictPolicy.conflictsWithLocalRemoval(false, 20, true, 30))
        assertFalse(RestoreConflictPolicy.conflictsWithLocalRemoval(false, null, true, null))
        assertFalse(RestoreConflictPolicy.conflictsWithLocalRemoval(true, 20, true, 10))
    }

    @Test
    fun `incoming sync must not rewind local favorite event time`() {
        assertEquals(20L, RestoreConflictPolicy.favoriteTimestamp(20, 10))
        assertEquals(20L, RestoreConflictPolicy.favoriteTimestamp(20, null))
        assertEquals(30L, RestoreConflictPolicy.favoriteTimestamp(20, 30))
    }

    @Test
    fun `manual restore preserves progress bookmark and version from newer local chapter`() {
        val incoming = Chapter.create().copy(lastPageRead = 2, version = 1)
        val local = Chapter.create().copy(read = true, bookmark = true, lastPageRead = 12, version = 7)
        val result = RestoreConflictPolicy.mergeManualProgress(incoming, local)
        assertTrue(result.read)
        assertTrue(result.bookmark)
        assertEquals(12L, result.lastPageRead)
        assertEquals(7L, result.version)
    }

    @Test
    fun `manual restore can add progress without dropping local version`() {
        val incoming = Chapter.create().copy(read = true, lastPageRead = 12, version = 3)
        val local = Chapter.create().copy(lastPageRead = 2, version = 7)
        val result = RestoreConflictPolicy.mergeManualProgress(incoming, local)
        assertTrue(result.read)
        assertEquals(12L, result.lastPageRead)
        assertEquals(7L, result.version)
    }
}
