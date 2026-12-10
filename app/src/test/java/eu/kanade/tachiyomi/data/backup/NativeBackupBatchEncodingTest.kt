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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@OptIn(ExperimentalSerializationApi::class)
class NativeBackupBatchEncodingTest {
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
