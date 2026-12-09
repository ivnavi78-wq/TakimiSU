package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference

class SyncServiceMergeTest {

    private val syncPreferences = SyncPreferences(
        InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference(Preference.appStateKey("unique_device_id"), "device", ""),
                InMemoryPreferenceStore.InMemoryPreference("sync_service", 0, 0),
            ),
        ),
    )

    private val service = object : SyncService(mockk(), Json, syncPreferences) {
        override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup? = null

        fun merge(local: Backup, remote: Backup) = mergeSyncData(SyncData(backup = local), SyncData(backup = remote))

        fun validateUpload(backup: Backup) = validateOutgoingBackup(backup)
    }

    @Test
    fun `first upload refuses connection secrets and local identity preferences`() {
        service.validateUpload(Backup(emptyList()))
        for (key in listOf("connection_sync_client_api_key", "connection_webdav_password", "connection_google_drive_refresh_token", "takimisu_pinned_manga_ids_v1")) {
            val backup = Backup(emptyList(), backupPreferences = listOf(BackupPreference(key, StringPreferenceValue("fixture"))))
            assertThrows(IllegalStateException::class.java) { service.validateUpload(backup) }
        }
    }

    private val categories = listOf(BackupCategory(name = "Reading", order = 1))

    private fun manga(
        favorite: Boolean,
        version: Long,
        favoriteModifiedAt: Long?,
        categories: List<Long> = emptyList(),
        dateAdded: Long = 0,
    ) = BackupManga(source = 1, url = "/manga/1", title = "Manga").apply {
        this.favorite = favorite
        this.version = version
        this.favoriteModifiedAt = favoriteModifiedAt
        this.categories = categories
        this.dateAdded = dateAdded
    }

    private fun mergedBackup(local: BackupManga, remote: BackupManga): Backup = service.merge(
        local = Backup(backupManga = listOf(local), backupCategories = categories),
        remote = Backup(backupManga = listOf(remote), backupCategories = categories),
    ).backup!!

    private fun mergedManga(local: BackupManga, remote: BackupManga): BackupManga =
        mergedBackup(local, remote).backupManga.single()

    private fun categoryNames(backup: Backup): List<String> {
        val byOrder = backup.backupCategories.associateBy { it.order }
        return backup.backupManga.single().categories.map { byOrder.getValue(it).name }
    }

    @Test
    fun `a removal survives a later library update on the other device`() {
        // The other device refreshed the entry after this one removed it, so its version is higher
        val local = manga(favorite = false, version = 3, favoriteModifiedAt = 200)
        val remote = manga(favorite = true, version = 5, favoriteModifiedAt = 100, categories = listOf(1))

        val merged = mergedManga(local, remote)

        merged.favorite shouldBe false
        merged.favoriteModifiedAt shouldBe 200
        merged.version shouldBe 5
    }

    @Test
    fun `a re-add on the other device wins over an older removal with a higher version`() {
        val local = manga(favorite = false, version = 5, favoriteModifiedAt = 100)
        val remote = manga(favorite = true, version = 3, favoriteModifiedAt = 200, categories = listOf(1), dateAdded = 42)

        val backup = mergedBackup(local, remote)
        val merged = backup.backupManga.single()

        merged.favorite shouldBe true
        merged.favoriteModifiedAt shouldBe 200
        merged.dateAdded shouldBe 42
        categoryNames(backup) shouldContainExactly listOf("Reading")
    }

    @Test
    fun `the newer version keeps its library state when it also changed it last`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = 200, categories = listOf(1))
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        val backup = mergedBackup(local, remote)
        val merged = backup.backupManga.single()

        merged.favorite shouldBe true
        categoryNames(backup) shouldContainExactly listOf("Reading")
    }

    @Test
    fun `a missing library change time counts as the oldest`() {
        val local = manga(favorite = true, version = 5, favoriteModifiedAt = null)
        val remote = manga(favorite = false, version = 3, favoriteModifiedAt = 100)

        mergedManga(local, remote).favorite shouldBe false
    }
}
