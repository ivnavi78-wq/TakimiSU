package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SyncSnapshotPolicyTest {
    // KMK -->
    @Test
    fun `invalid bookmark clocks are rejected even on first upload`() {
        fun snapshot(clock: Long) = Backup(
            listOf(BackupManga(1, "/one", chapters = listOf(BackupChapter("/one/1", "One", bookmarkVersion = clock)))),
        )
        SyncSnapshotPolicy.validate(snapshot(0))
        SyncSnapshotPolicy.validate(snapshot(1))
        for (clock in listOf(-1L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            val failure = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
                SyncSnapshotPolicy.validate(snapshot(clock))
            }
            assertEquals("bookmark_version", failure.reason)
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `legacy and modern tracker ids may coexist only when they identify the same media`() {
        fun snapshot(legacy: Int, current: Long): Backup {
            val row = BackupTracking(syncId = 1, libraryId = 9, mediaIdInt = legacy, mediaId = current)
            return Backup(listOf(BackupManga(source = 1, url = "/fixture", tracking = listOf(row))))
        }
        SyncSnapshotPolicy.validate(snapshot(41, 0))
        SyncSnapshotPolicy.validate(snapshot(0, 42))
        SyncSnapshotPolicy.validate(snapshot(41, 41))
        val failure = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(snapshot(41, 42))
        }
        assertEquals("ambiguous_tracker_binding", failure.reason)
    }

    @Test
    fun `unresolved chapters isolate their owner in upload and restore including remote removals`() {
        val duplicates = List(3) { BackupChapter("/same", "Same release", read = it == 0, bookmark = it == 1) }
        val held = BackupManga(source = 2, url = "/shared", chapters = duplicates)
        val normal = BackupManga(source = 1, url = "/shared")
        val tombstone = BackupManga(source = 2, url = "/shared", favorite = false)
        val conflicts = setOf(held.source to held.url)
        assertEquals(2, SyncSnapshotPolicy.duplicateChapterRows(held))
        assertEquals(listOf(normal), SyncSnapshotPolicy.withoutConflicts(listOf(held, normal), conflicts))
        assertEquals(listOf(normal), SyncSnapshotPolicy.withoutConflicts(listOf(tombstone, normal), conflicts))
        assertEquals(duplicates, held.chapters)
    }
    // KMK <--

    @Test
    fun `local identity is absent unique or rejected as ambiguous`() {
        assertNull(SyncSnapshotPolicy.uniqueMatch<String>(null))
        assertNull(SyncSnapshotPolicy.uniqueMatch(emptyList<String>()))
        assertEquals("fixture", SyncSnapshotPolicy.uniqueMatch(listOf("fixture")))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.uniqueMatch(listOf("fixture", "other"))
        }
    }

    @Test
    fun `same URL in different sources is valid but duplicate identity is not`() {
        val first = BackupManga(source = 1, url = "/fixture")
        val second = BackupManga(source = 2, url = "/fixture")
        SyncSnapshotPolicy.validate(Backup(listOf(first, second)))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(first, BackupManga(source = 1, url = "/fixture"))))
        }
    }

    @Test
    fun `distinct releases sharing URL are valid even without a counterpart to merge`() {
        val manga = BackupManga(
            source = 1,
            url = "/fixture",
            chapters = listOf(
                BackupChapter(url = "/chapter", name = "First"),
                BackupChapter(url = "/chapter", name = "Second"),
            ),
        )
        SyncSnapshotPolicy.validate(Backup(listOf(manga)))
    }

    // KMK -->
    @Test
    fun `indistinguishable releases remain rejected without selecting arbitrary rows`() {
        val manga = BackupManga(
            source = 1,
            url = "/fixture",
            chapters = listOf(
                BackupChapter("/chapter", "Same", scanlator = null, dateFetch = 10),
                BackupChapter("/chapter", "Same", scanlator = " ", dateFetch = 20, read = true),
            ),
        )
        val error = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
        assertEquals("duplicate_chapter", error.reason)
        assertEquals(mapOf("duplicate_chapter_titles" to 1, "duplicate_chapter_rows" to 1), error.counts)
    }
    // KMK <--

    @Test
    fun `first upload rejects missing category references`() {
        val manga = BackupManga(source = 1, url = "/fixture", categories = listOf(7L))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
        SyncSnapshotPolicy.validate(Backup(listOf(manga), backupCategories = listOf(BackupCategory("Fixture", order = 7))))
        manga.categories = listOf(-1L)
        SyncSnapshotPolicy.validate(Backup(listOf(manga)))
    }

    @Test
    fun `session IDs cannot refer to different manga or sources`() {
        val session = BackupReadingSession("fixture-session", 100, 20)
        val history = BackupHistory("/chapter", 100, 20, listOf(session))
        val local = BackupManga(source = 1, url = "/first", history = listOf(history))
        val other = BackupManga(source = 2, url = "/first", history = listOf(history))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(local, other)))
        }
        other.source = 1
        other.url = "/second"
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(local, other)))
        }
    }

    @Test
    fun `identical session repeats are valid but conflicting payloads and chapter owners fail`() {
        val session = BackupReadingSession("fixture-session", 100, 20)
        val history = BackupHistory("/chapter", 100, 20, listOf(session))
        val manga = BackupManga(source = 1, url = "/fixture", history = listOf(history, history.copy()))
        SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        manga.history = listOf(history, history.copy(url = "/other"))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
        manga.history = listOf(history, history.copy(readingSessions = listOf(session.copy(durationMillis = 30))))
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
    }

    @Test
    fun `invalid sessions are rejected even in one-sided history-only snapshots`() {
        val manga = BackupManga(source = 1, url = "/fixture")
        for (session in listOf(
            BackupReadingSession("", 100, 20),
            BackupReadingSession("fixture", 0, 1),
            BackupReadingSession("fixture", 100, 0),
            BackupReadingSession("fixture", 100, 101),
        )) {
            manga.history = listOf(BackupHistory("/chapter", 100, 20, listOf(session)))
            assertThrows(IllegalArgumentException::class.java) {
                SyncSnapshotPolicy.validate(Backup(listOf(manga)))
            }
        }
    }

    @Test
    fun `chapter identity is scoped to its manga and settings-only snapshots are valid`() {
        val first = BackupManga(source = 1, url = "/first", chapters = listOf(BackupChapter("/chapter", "First")))
        val second = BackupManga(source = 1, url = "/second", chapters = listOf(BackupChapter("/chapter", "Second")))
        SyncSnapshotPolicy.validate(Backup(listOf(first, second)))
        SyncSnapshotPolicy.validate(Backup(emptyList()))
    }

    @Test
    fun `unresolved legacy history reports anonymous aggregate conflicts`() {
        val history = BackupHistory(
            url = "/chapter",
            lastRead = 100,
        )
        val chapters = listOf(BackupChapter("/chapter", "First"), BackupChapter("/chapter", "Second"))
        val first = BackupManga(source = 1, url = "/first", chapters = chapters, history = listOf(history, history.copy()))
        val second = BackupManga(source = 1, url = "/second", chapters = chapters, history = listOf(history.copy()))
        val error = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(first, second)))
        }
        assertEquals("ambiguous_history_chapter", error.reason)
        assertEquals(mapOf("ambiguous_history_titles" to 2, "ambiguous_history_rows" to 3), error.counts)
    }

    // KMK -->
    @Test
    fun `history release must identify a chapter in its own snapshot`() {
        val chapter = BackupChapter("/chapter", "First", chapterNumber = 1f)
        val history = BackupHistory(
            "/chapter",
            100,
            chapterIdentity = BackupHistoryChapterIdentity("First", " ", 1f, 999L, 888L, 7L),
        )
        val manga = BackupManga(source = 1, url = "/fixture", chapters = listOf(chapter), history = listOf(history))
        SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        manga.history = listOf(history.copy(chapterIdentity = history.chapterIdentity!!.copy(name = "Other")))
        assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
    }

    @Test
    fun `history-only repeated release observations cannot silently collapse distinct rows`() {
        val history = BackupHistory(
            "/chapter",
            100,
            chapterIdentity = BackupHistoryChapterIdentity("First", null, 1f, 10L, 20L, 0L),
        )
        val manga = BackupManga(source = 1, url = "/fixture", history = listOf(history, history.copy()))
        SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        manga.history = listOf(history, history.copy(chapterIdentity = history.chapterIdentity!!.copy(dateFetch = 30L)))
        val error = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
        assertEquals("ambiguous_history_chapter", error.reason)
        assertEquals(mapOf("ambiguous_history_titles" to 1, "ambiguous_history_rows" to 2), error.counts)
    }

    @Test
    fun `history-only export detects an indistinguishable sibling without a history row`() {
        val first = BackupChapter("/chapter", "First", chapterNumber = 1F)
        val second = BackupChapter("/chapter", "Second", chapterNumber = 2F)
        val history = BackupHistory("/chapter", 100, chapterIdentity = SyncChapterIdentityPolicy.identity(first))
        val split = setOf("/chapter")
        fun keys(vararg chapters: BackupChapter) = chapters.map { SyncChapterIdentityPolicy.key(it, split) }

        assertEquals(0, SyncChapterIdentityPolicy.unresolvedHistoryCount(listOf(history), keys(first, second)))
        assertEquals(1, SyncChapterIdentityPolicy.unresolvedHistoryCount(listOf(history), keys(first, first)))
        assertEquals(1, SyncChapterIdentityPolicy.unresolvedHistoryCount(listOf(history), keys(second)))
        assertEquals(0, SyncChapterIdentityPolicy.unresolvedHistoryCount(listOf(history.copy(chapterIdentity = null)), emptyList()))
    }
    // KMK <--
}
