package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.sync.service.SyncMergePolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class BackupChapterBookmarkTest {
    @Serializable
    private data class LegacyChapter(
        @ProtoNumber(1) val url: String,
        @ProtoNumber(2) val name: String,
        @ProtoNumber(5) val bookmark: Boolean = false,
        @ProtoNumber(6) val lastPageRead: Long = 0,
        @ProtoNumber(12) val version: Long = 0,
    )

    @Test
    fun `old archives have no independent edit and new removals survive protobuf and domain conversion`() {
        val legacy = LegacyChapter("/chapter", "One", bookmark = true, lastPageRead = 11, version = 12)
        val bytes = ProtoBuf.encodeToByteArray(LegacyChapter.serializer(), legacy)
        val old = ProtoBuf.decodeFromByteArray(BackupChapter.serializer(), bytes)
        assertEquals(0L, old.bookmarkVersion)
        assertTrue(old.bookmark)
        val removal = BackupChapter("/chapter", "One", bookmarkVersion = 2)
        val merged = SyncMergePolicy.mergeChapter(old, removal, false)
        val wire = ProtoBuf.encodeToByteArray(BackupChapter.serializer(), merged)
        assertEquals(legacy.copy(bookmark = false), ProtoBuf.decodeFromByteArray(LegacyChapter.serializer(), wire))
        val chapter = ProtoBuf.decodeFromByteArray(BackupChapter.serializer(), wire).toChapterImpl()
        assertFalse(chapter.bookmark)
        assertEquals(2L, chapter.bookmarkVersion)
        assertEquals(12L, chapter.version)
        assertEquals(11L, chapter.lastPageRead)
    }

    @Test
    fun `an older writer drops the revision but its page turn cannot erase a known bookmark`() {
        val mark = BackupChapter("/chapter", "One", bookmark = true, bookmarkVersion = 1)
        val wire = ProtoBuf.encodeToByteArray(BackupChapter.serializer(), mark)
        val old = ProtoBuf.decodeFromByteArray(LegacyChapter.serializer(), wire)
        assertTrue(old.bookmark)
        val edited = old.copy(bookmark = false, version = 9, lastPageRead = 8)
        val legacyBytes = ProtoBuf.encodeToByteArray(LegacyChapter.serializer(), edited)
        val reread = ProtoBuf.decodeFromByteArray(BackupChapter.serializer(), legacyBytes)
        val merged = SyncMergePolicy.mergeChapter(reread, mark, false)
        assertTrue(merged.bookmark)
        assertEquals(1L, merged.bookmarkVersion)
        assertEquals(8L, merged.lastPageRead)
    }
}
// KMK <--
