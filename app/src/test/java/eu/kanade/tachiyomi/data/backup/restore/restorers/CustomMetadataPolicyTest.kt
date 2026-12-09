package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.CustomMangaInfo

class CustomMetadataPolicyTest {
    private fun fixture() = BackupManga(source = 1, url = "/fixture")

    @Test
    fun `local edit survives higher remote chapter version without mixing metadata fields`() {
        val local = fixture().apply {
            customTitle = "Local"
            version = 1
        }
        val remote = fixture().apply {
            customTitle = "Remote"
            customAuthor = "Remote author"
            version = 99
        }
        val target = fixture()
        CustomMetadataPolicy.copyPreferred(target, local, remote, true)
        assertEquals(CustomMangaInfo(id = 7, title = "Local"), CustomMetadataPolicy.fromBackup(target, 7))
        assertEquals("Remote author", remote.customAuthor)
    }

    @Test
    fun `missing local edit can import remote metadata without copying device ID`() {
        val remote = fixture().apply {
            customTitle = "Remote"
            customStatus = 2
        }
        val target = fixture()
        assertNull(CustomMetadataPolicy.fromBackup(target, 7))
        CustomMetadataPolicy.copyPreferred(target, fixture(), remote, true)
        assertEquals(CustomMangaInfo(id = 7, title = "Remote", status = 2L), CustomMetadataPolicy.fromBackup(target, 7))
    }

    @Test
    fun `disabled custom sync preserves remote fields in shared snapshot`() {
        val local = fixture().apply { customTitle = "Local" }
        val remote = fixture().apply {
            customTitle = "Remote"
            customGenre = listOf("fixture")
        }
        val target = fixture()
        CustomMetadataPolicy.copyPreferred(target, local, remote, false)
        assertEquals(CustomMetadataPolicy.fromBackup(remote, 7), CustomMetadataPolicy.fromBackup(target, 7))
    }
}
