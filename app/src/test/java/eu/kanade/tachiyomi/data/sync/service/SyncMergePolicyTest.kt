package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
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

    // KMK -->
    @Test
    fun `a bookmark and two page turns survive in either order including replay and later removal`() {
        val mark = BackupChapter("same", "one", bookmark = true, bookmarkVersion = 1)
        val pages = BackupChapter("same", "one", lastPageRead = 2, version = 2)
        val removal = BackupChapter("same", "one", bookmarkVersion = 2)
        val read = BackupChapter("same", "one", lastPageRead = 12, read = true, version = 12, bookmark = true, bookmarkVersion = 1)
        val reset = BackupChapter("same", "one", version = 13, bookmark = true, bookmarkVersion = 1)

        fun merge(a: BackupChapter, b: BackupChapter, marked: Boolean, clock: Long, progress: BackupChapter): BackupChapter {
            val result = SyncMergePolicy.mergeChapter(a, b, false)
            for (chapter in listOf(result, SyncMergePolicy.mergeChapter(b, a, true))) {
                assertEquals(marked, chapter.bookmark)
                assertEquals(clock, chapter.bookmarkVersion)
                assertEquals(progress.version, chapter.version)
                assertEquals(progress.lastPageRead, chapter.lastPageRead)
                assertEquals(progress.read, chapter.read)
            }
            return result
        }

        val marked = merge(mark, pages, true, 1, pages)
        val cleared = merge(marked, removal, false, 2, pages)
        val finished = merge(cleared, read, false, 2, read)
        val unread = merge(finished, reset, false, 2, reset)
        for (stale in listOf(mark, removal, read, marked, cleared, finished, unread)) {
            merge(unread, stale, false, 2, reset)
        }
    }

    @Test
    fun `merging three peers in any order converges on the same progress and bookmark`() {
        fun state(c: BackupChapter) = listOf(c.read, c.lastPageRead, c.version, c.bookmark, c.bookmarkVersion)
        fun merge(a: BackupChapter, b: BackupChapter) = SyncMergePolicy.mergeChapter(a, b, false)
        val cases = buildList {
            for (revision in 0L..2L) {
                for (progress in 0L..2L) {
                    for (marked in listOf(true, false)) {
                        add(
                            BackupChapter(
                                "/same",
                                "One",
                                bookmark = marked,
                                bookmarkVersion = revision,
                                version = progress,
                                read = marked,
                                lastPageRead = if (marked) 3 else 7,
                            ),
                        )
                    }
                }
            }
        }
        for (a in cases) {
            assertEquals(state(a), state(merge(a, a)))
            for (b in cases) {
                assertEquals(state(merge(a, b)), state(merge(b, a)))
                for (c in cases) {
                    assertEquals(state(merge(merge(a, b), c)), state(merge(a, merge(b, c))))
                }
            }
        }
    }
    // KMK <--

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

    // KMK -->
    @Test
    fun `legacy missing category id cannot hijack system defaults or filter sets`() {
        val legacy = listOf(BackupCategory("Legacy", order = 4), BackupCategory("Remote", order = 7, id = 82))
        val merged = SyncMergePolicy.mergeCategories(listOf(BackupCategory("Local", order = 2, id = 82)), legacy)
        val system = BackupPreference("default_category", IntPreferenceValue(0))
        val filters = BackupPreference("download_new_categories", StringSetPreferenceValue(setOf("0", "82")))
        val mapped = SyncMergePolicy.remapCategoryPreferences(listOf(system, filters), legacy, merged)
        assertEquals(system, mapped.first())
        val remote = merged.single { it.name == "Remote" }.id.toString()
        assertEquals(StringSetPreferenceValue(setOf("0", remote)), mapped.last().value)
        assertEquals(listOf(system), SyncMergePolicy.remapCategoryPreferences(listOf(system), emptyList(), emptyList()))
        val duplicate = legacy + BackupCategory("Ambiguous", order = 8, id = 82)
        assertTrue(SyncMergePolicy.remapCategoryPreferences(listOf(filters), duplicate, merged).isEmpty())
    }

    @Test
    fun `chapter metadata converges without treating a newer metadata timestamp as a bookmark reset`() {
        val old = BackupChapter("fixture", "Old", version = 3, bookmark = true, lastPageRead = 5)
        val latest = BackupChapter("fixture", "Updated", version = 3, lastModifiedAt = 17, memo = byteArrayOf(1))
        for ((a, b) in listOf(old to latest, latest to old)) {
            val merged = SyncMergePolicy.mergeChapter(a, b, false)
            assertEquals("Updated", merged.name)
            assertEquals(17L, merged.lastModifiedAt)
            assertTrue(merged.memo.contentEquals(latest.memo))
            assertTrue(merged.bookmark)
            assertEquals(5L, merged.lastPageRead)
        }
        val reset = BackupChapter("fixture", "Reset", version = 4, bookmark = false)
        val merged = SyncMergePolicy.mergeChapter(latest, reset, false)
        assertEquals("Reset", merged.name)
        assertFalse(merged.bookmark)
    }
    // KMK <--

    @Test
    fun `ambiguous order within one snapshot fails closed`() {
        val local = listOf(BackupCategory("A", order = 1), BackupCategory("B", order = 1))
        assertThrows(IllegalStateException::class.java) {
            SyncMergePolicy.mergeCategories(local, emptyList())
        }
    }
}
