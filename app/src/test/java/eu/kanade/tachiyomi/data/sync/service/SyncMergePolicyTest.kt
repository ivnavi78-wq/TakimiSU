package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncMergePolicyTest {
    @Test
    fun `shared preference key is retained with local value`() {
        val local = BackupPreference("fixture", IntPreferenceValue(1))
        val remote = BackupPreference("fixture", IntPreferenceValue(2))
        assertEquals(listOf(local), SyncMergePolicy.mergePreferences(listOf(local), listOf(remote)))
    }

    @Test
    fun `equal chapter versions preserve reading and bookmarks`() {
        val local = BackupChapter("fixture", "Chapter", read = true, version = 3, lastPageRead = 10)
        val remote = BackupChapter("fixture", "Chapter", bookmark = true, version = 3, lastPageRead = 4)
        val result = SyncMergePolicy.mergeChapter(local, remote, false)
        assertTrue(result.read)
        assertTrue(result.bookmark)
        assertEquals(10L, result.lastPageRead)
        assertFalse(local.bookmark)
        assertFalse(remote.read)
    }

    @Test
    fun `newer chapter version can represent an intentional progress reset`() {
        val older = BackupChapter("fixture", "Chapter", read = true, version = 2, lastPageRead = 10)
        val newer = BackupChapter("fixture", "Chapter", read = false, version = 3)
        val result = SyncMergePolicy.mergeChapter(older, newer, false)
        assertFalse(result.read)
        assertEquals(0L, result.lastPageRead)
        assertEquals(3L, result.version)
    }

    @Test
    fun `newer explicit bookmark removal survives merge in either direction`() {
        val older = BackupChapter("fixture", "Chapter", bookmark = true, version = 2)
        val newer = BackupChapter("fixture", "Chapter", bookmark = false, version = 3)
        assertFalse(SyncMergePolicy.mergeChapter(older, newer, false).bookmark)
        assertFalse(SyncMergePolicy.mergeChapter(newer, older, false).bookmark)
    }

    @Test
    fun `category remapping rejects dangling orders but permits implicit system category`() {
        val original = mapOf(7L to BackupCategory("Fixture", order = 7))
        val merged = mapOf("Fixture" to BackupCategory("Fixture", order = 1))
        assertEquals(listOf(1L), SyncMergePolicy.remapCategoryOrders(listOf(-1L, 7L, 7L), original, merged))
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.remapCategoryOrders(listOf(7L, 8L), original, merged)
        }
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.remapCategoryOrders(listOf(7L), original, emptyMap())
        }
    }

    @Test
    fun `history snapshots use max duration and union of session IDs`() {
        val a = BackupReadingSession("a", 100, 20)
        val b = BackupReadingSession("b", 200, 30)
        val local = BackupHistory("fixture", 100, 40, listOf(a))
        val remote = BackupHistory("fixture", 200, 50, listOf(a, b))
        val merged = SyncMergePolicy.mergeHistory(listOf(local), listOf(remote)).single()
        assertEquals(200L, merged.lastRead)
        assertEquals(50L, merged.readDuration)
        assertEquals(listOf(a, b), merged.readingSessions)
        assertEquals(merged, SyncMergePolicy.mergeHistory(listOf(merged), listOf(remote)).single())
    }

    @Test
    fun `history merge preserves first occurrence order and rejects cross chapter session reuse`() {
        val a = BackupReadingSession("a", 100, 20)
        val b = BackupReadingSession("b", 200, 30)
        val first = BackupHistory("/first", 100, 20, listOf(a, a))
        val second = BackupHistory("/second", 200, 30, listOf(b))
        assertEquals(
            listOf(first.copy(readingSessions = listOf(a)), second),
            SyncMergePolicy.mergeHistory(listOf(first, second), listOf(first)),
        )
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.mergeHistory(listOf(first), listOf(second.copy(readingSessions = listOf(a))))
        }
    }

    @Test
    fun `conflicting reading session is rejected`() {
        val a = BackupHistory("fixture", 100, 20, listOf(BackupReadingSession("a", 100, 20)))
        val b = BackupHistory("fixture", 100, 30, listOf(BackupReadingSession("a", 100, 30)))
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.mergeHistory(listOf(a), listOf(b))
        }
    }

    @Test
    fun `same order on different devices does not collapse categories`() {
        val local = listOf(BackupCategory("A", order = 1, id = 7))
        val remote = listOf(BackupCategory("B", order = 1, id = 7))
        val merged = SyncMergePolicy.mergeCategories(local, remote)
        assertEquals(listOf("A", "B"), merged.map { it.name })
        assertEquals(2, merged.map { it.order }.distinct().size)
        assertEquals(2, merged.map { it.id }.distinct().size)
        val pref = BackupPreference("default_category", IntPreferenceValue(7))
        val mapped = SyncMergePolicy.remapCategoryPreferences(listOf(pref), remote, merged).single()
        assertEquals(IntPreferenceValue(merged.last().id.toInt()), mapped.value)
    }

    @Test
    fun `ambiguous order within one snapshot fails closed`() {
        val local = listOf(BackupCategory("A", order = 1), BackupCategory("B", order = 1))
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.mergeCategories(local, emptyList())
        }
    }
}
