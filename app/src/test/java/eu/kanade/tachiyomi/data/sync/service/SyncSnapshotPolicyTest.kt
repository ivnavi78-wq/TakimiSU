package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SyncSnapshotPolicyTest {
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
    fun `duplicate chapters rejected even without a counterpart to merge`() {
        val manga = BackupManga(
            source = 1,
            url = "/fixture",
            chapters = listOf(
                BackupChapter(url = "/chapter", name = "First"),
                BackupChapter(url = "/chapter", name = "Second"),
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(manga)))
        }
    }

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
    fun `unsupported history release identities report anonymous aggregate conflicts`() {
        val history = BackupHistory(
            url = "/chapter",
            lastRead = 100,
            chapterIdentity = BackupHistoryChapterIdentity("Release", null, 1f, 10L, 20L, 0L),
        )
        val first = BackupManga(source = 1, url = "/first", history = listOf(history, history.copy()))
        val second = BackupManga(source = 1, url = "/second", history = listOf(history.copy()))
        val error = assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) {
            SyncSnapshotPolicy.validate(Backup(listOf(first, second)))
        }
        assertEquals("ambiguous_history_chapter", error.reason)
        assertEquals(mapOf("ambiguous_history_titles" to 2, "ambiguous_history_rows" to 3), error.counts)
    }
}
