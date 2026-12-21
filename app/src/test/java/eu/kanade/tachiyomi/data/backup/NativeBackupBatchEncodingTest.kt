package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.SyncChapterRestorePolicy
import eu.kanade.tachiyomi.data.sync.service.SyncChapterIdentityPolicy
import eu.kanade.tachiyomi.data.sync.service.SyncMergePolicy
import eu.kanade.tachiyomi.data.sync.service.SyncSnapshotPolicy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@OptIn(ExperimentalSerializationApi::class)
class NativeBackupBatchEncodingTest {
    // KMK -->
    @Test
    fun `native archive retains distinct printed releases and their reading sessions across sync and repeated restore`() = kotlinx.coroutines.runBlocking {
        val pages = BackupChapter("/c", "Release", dateUpload = 100, read = true, lastPageRead = 37)
        val marked = BackupChapter("/c", "Release", dateUpload = 200, bookmark = true)
        val chapters = listOf(pages, marked)
        val histories = chapters.mapIndexed { index, chapter ->
            BackupHistory("/c", 500, 20, listOf(BackupReadingSession("s$index", 500, 20)), SyncChapterIdentityPolicy.identity(chapter))
        }
        val book = BackupManga(source = 1, url = "/m", favorite = true, chapters = chapters, history = histories)
        val archive = PreparedBackupArchive()
        archive.encode({}) { emit -> emit(encode(Backup(listOf(book)))) }
        val file = Buffer()
        archive.writeTo(file) {}
        val verified = mutableListOf<Backup>()
        archive.verifyFragments(file, {}) { verified.add(ProtoBuf.decodeFromByteArray(Backup.serializer(), it)) }
        val restored = verified.single()
        SyncSnapshotPolicy.validate(restored)
        val copy = restored.backupManga.single()
        val merged = SyncMergePolicy.mergeChapters(chapters, copy.chapters.reversed())
        val history = SyncMergePolicy.mergeHistory(histories, copy.history.reversed(), chapters, copy.chapters, merged)
        val local = chapters.mapIndexed { index, chapter -> chapter.toChapterImpl().copy(id = index + 1L, dateFetch = 999L) }
        val pairs = SyncChapterRestorePolicy.match(merged.map { it.toChapterImpl() }, local.reversed())
        val targets = pairs.map { (incoming, saved) ->
            val applied = SyncChapterRestorePolicy.merge(incoming, checkNotNull(saved))
            assertEquals(incoming.bookmark, applied.bookmark)
            assertEquals(incoming.read, applied.read)
            assertEquals(incoming.lastPageRead, applied.lastPageRead)
            SyncChapterRestorePolicy.RestoredChapter(incoming, applied.id)
        }
        assertEquals(listOf(1L, 2L), history.map { SyncChapterRestorePolicy.historyTarget(it, targets, local) })
        assertEquals(listOf("s0", "s1"), history.flatMap { it.readingSessions }.map { it.id })
        assertEquals(2, SyncMergePolicy.mergeChapters(merged, copy.chapters).size)
    }
    // KMK <--

    private fun encode(backup: Backup): ByteArray = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

    @Test
    fun `native batch encoding matches single envelope including all metadata sections`() {
        val entries = (1..65).map { i ->
            BackupManga(
                source = i.toLong() % 2,
                url = "/fixture/$i",
                title = "Synthetic $i",
                chapters = listOf(BackupChapter("/chapter", "Chapter", bookmark = true, lastPageRead = 3)),
                categories = listOf(7L),
                history = listOf(BackupHistory("/chapter", 100, 20, listOf(BackupReadingSession("session-$i", 100, 20)))),
                tracking = listOf(BackupTracking(syncId = 1, libraryId = 2, mediaId = 3)),
            )
        }
        val preference = BackupPreference("fixture", StringPreferenceValue("portable fixture"))
        val search = BackupSavedSearch("fixture", source = 1)
        val backup = Backup(
            backupManga = entries,
            backupCategories = listOf(BackupCategory("fixture", order = 7, id = 3)),
            backupSources = listOf(BackupSource("fixture", 1)),
            backupPreferences = listOf(preference),
            backupSourcePreferences = listOf(BackupSourcePreferences("fixture", listOf(preference))),
            backupExtensionStores = listOf(BackupExtensionStore("fixture", "fixture", null, "key", "", null, false, null)),
            backupSavedSearches = listOf(search),
            backupFeeds = listOf(BackupFeed(source = 1, savedSearch = search)),
        )

        for (size in listOf(0, 1, 32, 33, entries.size)) {
            val selected = entries.take(size)
            val buffer = Buffer()
            for (batch in selected.chunked(32)) {
                BoundedBackupPayload.appendEncoded(buffer, encode(Backup(backupManga = batch)))
            }
            BoundedBackupPayload.appendEncoded(buffer, encode(backup.copy(backupManga = emptyList())))
            val actual = buffer.readByteArray()
            assertArrayEquals(encode(backup.copy(backupManga = selected)), actual)
            val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), actual)
            assertEquals(selected.map { it.url }, decoded.backupManga.map { it.url })
            assertArrayEquals(actual, encode(decoded))
        }
    }

    // KMK -->
    @Test
    fun `readback validates batches and the metadata-only fragment without a whole-library object`() = kotlinx.coroutines.runBlocking {
        val archive = PreparedBackupArchive()
        val metadata = Backup(emptyList(), backupCategories = listOf(BackupCategory("fixture", order = 7, id = 3)))
        val saved = Buffer()
        val expected = Buffer()
        val sizes = mutableListOf<Int>()
        archive.encode({}) { emit ->
            for (batch in (1..1813).chunked(32)) {
                val rows = batch.map { i -> BackupManga(1, "/$i", "Title $i", chapters = listOf(BackupChapter("/$i", "Chapter"))) }
                val bytes = encode(Backup(rows))
                expected.write(bytes)
                emit(bytes)
            }
            emit(byteArrayOf())
            val end = encode(metadata)
            expected.write(end)
            emit(end)
        }
        archive.writeTo(saved) {}
        val actual = Buffer()
        archive.verifyFragments(saved, {}) { bytes ->
            val decoded = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)
            if (decoded.backupManga.isEmpty()) assertEquals("fixture", decoded.backupCategories.single().name)
            sizes += decoded.backupManga.size
            actual.write(encode(decoded))
        }
        assertEquals(List(56) { 32 } + listOf(21, 0), sizes)
        assertArrayEquals(expected.readByteArray(), actual.readByteArray())
    }
    // KMK <--

    @Test
    fun `session validator rejects conflicting ownership across separate batches`() {
        val session = BackupReadingSession("session", 100, 20)
        val first = BackupManga(source = 1, url = "/first", history = listOf(BackupHistory("/chapter", 100, 20, listOf(session))))
        val second = BackupManga(source = 1, url = "/second", history = first.history)
        val validator = ReadingSessionRestorePolicy.SnapshotValidator()
        validator.validate(listOf(first)) {}
        validator.validate(listOf(first)) {}
        assertThrows(IllegalStateException::class.java) {
            validator.validate(listOf(second)) {}
        }
    }
}
