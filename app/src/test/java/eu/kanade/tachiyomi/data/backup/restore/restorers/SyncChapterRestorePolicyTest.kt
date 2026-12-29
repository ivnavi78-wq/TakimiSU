package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.sync.service.SyncNoOpPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
class SyncChapterRestorePolicyTest {
    private val first = Chapter.create().copy(
        id = 10L,
        url = "/shared",
        name = "Release A",
        chapterNumber = 1.0,
        dateFetch = 100L,
    )
    private val second = first.copy(id = 20L, name = "Release B", scanlator = "Group B")

    @Test
    fun `bookmark edits survive page turns in either direction and replay`() {
        val reading = first.copy(version = 3L, lastPageRead = 2L)
        val marked = first.copy(bookmark = true, bookmarkVersion = 1L)
        val cleared = first.copy(bookmarkVersion = 2L)
        val afterMark = reading.copy(bookmark = true, bookmarkVersion = 1L)
        val afterClear = reading.copy(bookmarkVersion = 2L)
        assertEquals(afterMark, SyncChapterRestorePolicy.merge(marked, reading))
        assertEquals(afterMark, SyncChapterRestorePolicy.merge(reading, marked))
        assertEquals(afterClear, SyncChapterRestorePolicy.merge(cleared, afterMark))
        assertEquals(afterClear, SyncChapterRestorePolicy.merge(afterMark, cleared))
        assertEquals(afterClear, SyncChapterRestorePolicy.merge(marked, afterClear))
        assertEquals(afterClear, SyncChapterRestorePolicy.merge(afterClear, reading))
    }

    @Test
    fun `applying only a removal revision preserves the local row and blocks a legacy bookmark`() {
        val cleared = first.copy(id = 0L, dateFetch = 7L, lastModifiedAt = 10L, bookmarkVersion = 2L)
        val restored = SyncChapterRestorePolicy.merge(cleared, first)
        assertEquals(first.copy(bookmarkVersion = 2L), restored)
        assertEquals(restored, SyncChapterRestorePolicy.merge(cleared, restored))
        val legacy = first.copy(bookmark = true, version = 100L, read = true)
        assertEquals(restored.copy(version = 100L, read = true), SyncChapterRestorePolicy.merge(legacy, restored))
    }

    @Test
    fun `same bookmark revision keeps a mark while two old clients compare shared versions`() {
        val marked = first.copy(bookmark = true)
        val progressed = first.copy(version = 5L)
        assertEquals(progressed, SyncChapterRestorePolicy.merge(marked, progressed))
        assertEquals(progressed, SyncChapterRestorePolicy.merge(progressed, marked))
        val selected = marked.copy(bookmarkVersion = 1L)
        val cleared = progressed.copy(bookmarkVersion = 1L)
        val expected = progressed.copy(bookmark = true, bookmarkVersion = 1L)
        assertEquals(expected, SyncChapterRestorePolicy.merge(selected, cleared))
        assertEquals(expected, SyncChapterRestorePolicy.merge(cleared, selected))
    }

    @Test
    fun `shared URL preserves distinct release owners regardless of list order`() {
        val read = first.copy(id = 0L, read = true, lastPageRead = 35L, dateFetch = 300L)
        val marked = second.copy(id = 0L, bookmark = true, sourceOrder = 9L)
        val matches = SyncChapterRestorePolicy.match(listOf(marked, read), listOf(first, second))

        assertEquals(listOf(20L, 10L), matches.map { it.second?.id })
        assertEquals(listOf(marked, read), matches.map { it.first })
        val restored = matches.map { (incoming, local) -> SyncChapterRestorePolicy.RestoredChapter(incoming, local!!.id) }
        val history = history(read)
        assertEquals(10L, SyncChapterRestorePolicy.historyTarget(history, restored, listOf(second, first)))
        assertEquals(listOf(BackupReadingSession("session-a", 500L, 100L)), history.readingSessions)
        assertEquals(listOf(10L, 20L), SyncChapterRestorePolicy.match(listOf(read, marked), listOf(second, first)).map { it.second?.id })
    }

    @Test
    fun `same release duplicates cannot be assigned by fetch date or source order`() {
        val duplicate = first.copy(id = 30L, dateFetch = 800L, sourceOrder = 7L)
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.match(listOf(first), listOf(first, duplicate))
        }
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.match(listOf(first, duplicate), emptyList())
        }
    }

    @Test
    fun `unique URL history follows matched local row despite different release metadata`() {
        val incoming = first.copy(id = 0L, name = "Updated release name", scanlator = "Updated group")
        val matched = SyncChapterRestorePolicy.match(listOf(incoming), listOf(first)).single()
        val restored = listOf(SyncChapterRestorePolicy.RestoredChapter(matched.first, matched.second!!.id))

        assertEquals(first.id, SyncChapterRestorePolicy.historyTarget(history(incoming), restored, listOf(first)))
        assertEquals(first.id, SyncChapterRestorePolicy.historyTarget(BackupHistory(first.url, 500L), restored, emptyList()))
        assertEquals("Release A", first.name)
    }

    @Test
    fun `persisted release rename keeps its state when another release later shares the URL`() {
        val local = first.copy(version = 3L, read = true, bookmark = true, lastPageRead = 40L)
        val renamed = local.copy(id = 0L, name = "Release B", scanlator = null, version = 4L)
        val saved = SyncChapterRestorePolicy.merge(renamed, local)
        val laterRelease = first.copy(id = 0L, read = false, bookmark = false, lastPageRead = 0L)
        val next = SyncChapterRestorePolicy.match(listOf(laterRelease, renamed), listOf(saved))

        assertEquals("Release B", saved.name)
        assertNull(next[0].second)
        assertEquals(local.id, next[1].second?.id)
        assertEquals(true, next[1].second?.read)
        assertEquals(true, next[1].second?.bookmark)
        assertEquals(40L, next[1].second?.lastPageRead)
        assertEquals(local.name, SyncChapterRestorePolicy.merge(renamed, local.copy(version = 5L)).name)
    }

    @Test
    fun `history only sync resolves release without device local timestamps`() {
        val history = history(first.copy(dateFetch = 900L, sourceOrder = 100L))
        assertEquals(first.id, SyncChapterRestorePolicy.historyTarget(history, emptyList(), listOf(second, first)))
        assertNull(SyncChapterRestorePolicy.historyTarget(history, emptyList(), emptyList()))
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.historyTarget(history, emptyList(), listOf(second))
        }
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.historyTarget(history, emptyList(), listOf(first, first.copy(id = 30L)))
        }
    }

    @Test
    fun `deferred history is not a no-op on repeat and resolves after its chapter arrives`() {
        val known = history(first)
        val missingChapter = second.copy(url = "/not-fetched-yet")
        val missing = history(missingChapter).copy(
            readingSessions = listOf(BackupReadingSession("session-missing", 600L, 100L)),
        )
        for (deferred in listOf(missing, missing.copy(chapterIdentity = null))) {
            val remote = listOf(known, deferred)
            val unchanged = remote.map { it.copy() }
            repeat(2) {
                assertFalse(SyncNoOpPolicy.historyAlreadyApplied(listOf(known), remote))
                assertNull(SyncChapterRestorePolicy.historyTarget(deferred, emptyList(), emptyList()))
                assertEquals(unchanged, remote)
            }

            assertEquals(
                missingChapter.id,
                SyncChapterRestorePolicy.historyTarget(deferred, emptyList(), listOf(missingChapter)),
            )
            assertTrue(SyncNoOpPolicy.historyAlreadyApplied(listOf(known, deferred.copy()), remote))
            assertEquals(unchanged, remote)
        }
    }

    @Test
    fun `legacy URL history needs one proven originating chapter`() {
        val history = BackupHistory(first.url, 500L)
        val restored = listOf(SyncChapterRestorePolicy.RestoredChapter(first, first.id))
        assertEquals(first.id, SyncChapterRestorePolicy.historyTarget(history, restored, listOf(second, first)))
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.historyTarget(history, emptyList(), listOf(second, first))
        }
        assertThrows(IllegalStateException::class.java) {
            SyncChapterRestorePolicy.historyTarget(
                history,
                restored + SyncChapterRestorePolicy.RestoredChapter(second, second.id),
                listOf(second, first),
            )
        }
    }

    private fun history(chapter: Chapter) = BackupHistory(
        url = chapter.url,
        lastRead = 500L,
        readDuration = 100L,
        readingSessions = listOf(BackupReadingSession("session-a", 500L, 100L)),
        chapterIdentity = BackupHistoryChapterIdentity.from(chapter),
    )
}
// KMK <--
