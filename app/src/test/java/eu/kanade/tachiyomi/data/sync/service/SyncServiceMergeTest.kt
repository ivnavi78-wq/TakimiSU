package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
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

    // KMK -->
    @Test
    fun `tied explicit library actions preserve both complete rows and only hold the conflicting owner`() {
        val added = manga(true, 7, 200, listOf(1)).apply {
            notes = "added"
            chapters = listOf(chapter("A").apply { bookmark = true })
        }
        val removed = manga(false, 3, 200).apply {
            notes = "removed"
            chapters = listOf(chapter("B").apply { read = true })
        }
        val other = BackupManga(source = 2, url = added.url, title = "Other")
        for ((local, remote) in listOf(added to removed, removed to added)) {
            val outgoing = service.merge(
                Backup(backupManga = listOf(local, other), backupCategories = categories),
                Backup(backupManga = listOf(remote), backupCategories = categories),
            ).backup!!
            service.favoriteConflicts shouldBe setOf(1L to added.url)
            service.chapterConflicts.size shouldBe 0
            val saved = outgoing.backupManga.single { it.source == 1L }
            saved.favorite shouldBe remote.favorite
            saved.version shouldBe remote.version
            saved.notes shouldBe remote.notes
            saved.chapters shouldBe remote.chapters
            val categoryByOrder = outgoing.backupCategories.associateBy { it.order }
            saved.categories.map { categoryByOrder.getValue(it).name } shouldBe remote.categories.map { "Reading" }
            SyncSnapshotPolicy.withoutConflicts(outgoing.backupManga, service.favoriteConflicts).single().source shouldBe 2L
            added.chapters.single().bookmark shouldBe true
            removed.chapters.single().read shouldBe true
        }
        mergedManga(removed, manga(true, 4, 201)).favorite shouldBe true
        service.favoriteConflicts.size shouldBe 0
    }

    @Test
    fun `unclocked reading history cannot conflict with an unclocked favorite`() {
        val read = manga(false, 7, null)
        val favorite = manga(true, 3, null)
        mergedManga(read, favorite).favorite shouldBe true
        mergedManga(favorite, read).favorite shouldBe true
        service.favoriteConflicts.size shouldBe 0
    }

    private fun chapter(name: String, dateFetch: Long = 10, scanlator: String? = null) = BackupChapter(
        "/shared",
        name,
        scanlator = scanlator,
        dateFetch = dateFetch,
        chapterNumber = 1f,
        version = 3,
    )

    private fun releaseHistory(chapter: BackupChapter, session: BackupReadingSession) = BackupHistory(
        chapter.url,
        session.endedAtMillis,
        session.durationMillis,
        listOf(session),
        SyncChapterIdentityPolicy.identity(chapter),
    )

    private fun entry(chapters: List<BackupChapter> = emptyList(), history: List<BackupHistory> = emptyList()) =
        BackupManga(source = 1, url = "/manga/1", chapters = chapters, history = history)

    @Test
    fun `shared URL releases preserve separate progress history and sessions across protobuf round trip`() {
        val localFirst = chapter("First").apply {
            read = true
            lastPageRead = 10
        }
        val localSecond = chapter("Second").apply { bookmark = true }
        val remoteFirst = chapter("First", dateFetch = 500).apply { lastPageRead = 3 }
        val remoteSecond = chapter("Second", dateFetch = 600)
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(localFirst, localSecond), listOf(releaseHistory(localFirst, firstSession)))
        val remote = entry(
            listOf(remoteSecond, remoteFirst),
            listOf(releaseHistory(remoteSecond, secondSession), releaseHistory(remoteFirst, firstSession)),
        )

        val merged = mergedBackup(local, remote)
        val saved = merged.backupManga.single()
        saved.chapters.map { it.name } shouldContainExactly listOf("First", "Second")
        saved.chapters.map { it.read } shouldContainExactly listOf(true, false)
        saved.chapters.map { it.bookmark } shouldContainExactly listOf(false, true)
        saved.chapters.map { it.lastPageRead } shouldContainExactly listOf(10L, 0L)
        saved.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        saved.history.map { it.readDuration } shouldContainExactly listOf(20L, 30L)
        saved.history.map { it.readingSessions } shouldContainExactly listOf(listOf(firstSession), listOf(secondSession))

        val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), merged))
        service.validateUpload(decoded)
        mergedManga(decoded.backupManga.single(), remote).history shouldBe saved.history
        local.history.single().chapterIdentity?.dateFetch shouldBe 10L
        remote.history.last().chapterIdentity?.dateFetch shouldBe 500L
    }

    @Test
    fun `legacy history binds to its unique origin chapter when another release appears`() {
        val localFirst = chapter("First", scanlator = " ")
        val remoteFirst = chapter("First", dateFetch = 500)
        val remoteSecond = chapter("Second")
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(localFirst), listOf(BackupHistory("/shared", 100, 20, listOf(firstSession))))
        val remote = entry(
            listOf(remoteFirst, remoteSecond),
            listOf(releaseHistory(remoteSecond, secondSession)),
        )

        val merged = mergedManga(local, remote)
        merged.chapters.size shouldBe 2
        merged.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        merged.history.map { it.readingSessions.single().id } shouldContainExactly listOf("first-session", "second-session")
        mergedManga(merged, remote).history shouldBe merged.history
        local.history.single().chapterIdentity shouldBe null
    }

    @Test
    fun `unique URL keeps rename and newer deliberate progress reset with its history`() {
        val old = chapter("Old title").apply {
            read = true
            lastPageRead = 9
        }
        val renamed = chapter("New title", dateFetch = 500).apply { version = 4 }
        val firstSession = BackupReadingSession("first-session", 100, 20)
        val secondSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(listOf(old), listOf(releaseHistory(old, firstSession)))
        val remote = entry(listOf(renamed), listOf(releaseHistory(renamed, secondSession)))

        val merged = mergedManga(local, remote)
        merged.chapters.single().name shouldBe "New title"
        merged.chapters.single().read shouldBe false
        merged.chapters.single().lastPageRead shouldBe 0L
        merged.history.single().chapterIdentity shouldBe null
        merged.history.single().readingSessions shouldContainExactly listOf(firstSession, secondSession)
    }

    @Test
    fun `history-only exchanges retain release identity and reject unresolved legacy or reused sessions`() {
        val first = chapter("First")
        val second = chapter("Second")
        val session = BackupReadingSession("first-session", 100, 20)
        val otherSession = BackupReadingSession("second-session", 200, 30)
        val local = entry(history = listOf(releaseHistory(first, session)))
        val remote = entry(history = listOf(releaseHistory(second, otherSession)))

        val merged = mergedManga(local, remote)
        merged.chapters shouldBe emptyList()
        merged.history.map { it.chapterIdentity?.name } shouldContainExactly listOf("First", "Second")
        mergedManga(merged, remote).history shouldBe merged.history
        val unknown = entry(history = listOf(BackupHistory("/shared", 100, 20)))
        assertThrows(SyncSnapshotPolicy.InvalidSnapshot::class.java) { mergedManga(unknown, remote) }
        val conflicting = entry(history = listOf(releaseHistory(second, session)))
        assertThrows(IllegalStateException::class.java) { mergedManga(local, conflicting) }
    }
    // KMK <--
}
