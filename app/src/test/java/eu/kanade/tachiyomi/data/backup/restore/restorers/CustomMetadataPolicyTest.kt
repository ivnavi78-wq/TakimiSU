package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.CustomMangaInfo

class CustomMetadataPolicyTest {
    // KMK -->
    @Serializable
    private class LegacyRow(
        @ProtoNumber(1) val source: Long,
        @ProtoNumber(2) val url: String,
        @ProtoNumber(800) val customTitle: String? = null,
    )

    @Test
    fun `legacy protobuf omits the revision and skips new fields when reading new rows`() {
        val old = ProtoBuf.encodeToByteArray(LegacyRow.serializer(), LegacyRow(1L, "/fixture", "old"))
        val decoded = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), old)
        assertEquals(CustomMangaInfo(7, "old"), CustomMetadataPolicy.fromBackup(decoded, 7))
        decoded.customModifiedAt = 42L
        val bytes = ProtoBuf.encodeToByteArray(BackupManga.serializer(), decoded)
        assertEquals("old", ProtoBuf.decodeFromByteArray(LegacyRow.serializer(), bytes).customTitle)
        val blankGenres = fixture().apply {
            customGenre = emptyList()
            customEmptyGenre = true
            customModifiedAt = 42L
        }
        val genreBytes = ProtoBuf.encodeToByteArray(BackupManga.serializer(), blankGenres)
        val genreRoundTrip = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), genreBytes)
        assertEquals(emptyList<String>(), CustomMetadataPolicy.fromBackup(genreRoundTrip, 7)?.genre)
        val clear = fixture().apply {
            customCleared = true
            customModifiedAt = 43L
        }
        val roundTrip = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), ProtoBuf.encodeToByteArray(BackupManga.serializer(), clear))
        assertEquals(CustomMangaInfo(7, null, modifiedAtMillis = 43L), CustomMetadataPolicy.fromBackup(roundTrip, 7))
        assertNull(ProtoBuf.decodeFromByteArray(LegacyRow.serializer(), ProtoBuf.encodeToByteArray(BackupManga.serializer(), clear)).customTitle)
    }

    @Test
    fun `clear beats a stale edit and is superseded only by an equally recent or newer edit`() {
        val stale = fixture().apply {
            customTitle = "old"
            customModifiedAt = 42L
            version = 99L
        }
        val clear = fixture().apply {
            customCleared = true
            customModifiedAt = 43L
        }
        for ((a, b) in listOf(stale to clear, clear to stale)) {
            val merged = fixture()
            CustomMetadataPolicy.copyPreferred(merged, a, b, true)
            assertTrue(merged.customCleared)
            assertNull(merged.customTitle)
            assertEquals(43L, merged.customModifiedAt)
        }
        val local = CustomMetadataPolicy.fromBackup(stale, 7)
        val deleted = CustomMetadataPolicy.fromBackup(clear, 7)
        assertEquals(local, CustomMetadataPolicy.preferred(local, deleted, manual = true))
        assertEquals(deleted, CustomMetadataPolicy.preferred(deleted, local))
        val newer = checkNotNull(local).copy(modifiedAtMillis = 44L)
        assertEquals(newer, CustomMetadataPolicy.preferred(deleted, newer))
        val disabled = fixture()
        CustomMetadataPolicy.copyPreferred(disabled, clear, stale, false)
        assertFalse(disabled.customCleared)
        assertEquals(42L, disabled.customModifiedAt)
    }

    @Test
    fun `equal timestamps converge without mixing independent edits`() {
        val first = CustomMangaInfo(7, "same", genre = listOf("a", "b"), modifiedAtMillis = 77)
        val second = first.copy(genre = listOf("b", "a"))
        val removed = CustomMangaInfo(7, null, modifiedAtMillis = 77)
        for (a in listOf(first, second, removed)) {
            for (b in listOf(first, second, removed)) {
                val result = CustomMetadataPolicy.preferred(a, b)
                assertEquals(result, CustomMetadataPolicy.preferred(b, a))
                assertEquals(result, CustomMetadataPolicy.preferred(result, b))
                assertTrue(result == a || result == b)
            }
        }
        assertEquals(first, CustomMetadataPolicy.preferred(first, removed))
    }

    @Test
    fun `omission and malformed revisions cannot erase an edit`() {
        assertNull(CustomMetadataPolicy.fromBackup(fixture(), 7))
        assertFalse(CustomMetadataPolicy.valid(fixture().apply { customCleared = true }))
        assertFalse(CustomMetadataPolicy.valid(fixture().apply { customModifiedAt = 1L }))
        assertFalse(
            CustomMetadataPolicy.valid(
                fixture().apply {
                    customModifiedAt = -1L
                    customTitle = "old"
                },
            ),
        )
        assertFalse(
            CustomMetadataPolicy.valid(
                fixture().apply {
                    customModifiedAt = 2L
                    customTitle = "edit"
                    customCleared = true
                },
            ),
        )
    }
    // KMK <--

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
