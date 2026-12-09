package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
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
        val manga = BackupManga(source = 1, url = "/fixture", chapters = listOf(
            BackupChapter(url = "/chapter", name = "First"),
            BackupChapter(url = "/chapter", name = "Second"),
        ))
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
    fun `chapter identity is scoped to its manga and settings-only snapshots are valid`() {
        val first = BackupManga(source = 1, url = "/first", chapters = listOf(BackupChapter("/chapter", "First")))
        val second = BackupManga(source = 1, url = "/second", chapters = listOf(BackupChapter("/chapter", "Second")))
        SyncSnapshotPolicy.validate(Backup(listOf(first, second)))
        SyncSnapshotPolicy.validate(Backup(emptyList()))
    }
}
