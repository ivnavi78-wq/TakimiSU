package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class BackupHistoryChapterIdentityTest {
    private val first = Chapter.create().copy(
        id = 1,
        url = "/same",
        name = "Chapter 1",
        chapterNumber = 1.0,
        dateFetch = 100,
        sourceOrder = 1,
    )
    private val second = first.copy(id = 2, name = "Chapter 2", chapterNumber = 2.0)

    @Test
    fun `unique release can be restored after local ordering changes`() {
        val moved = first.copy(sourceOrder = 9, dateFetch = 200)
        assertEquals(moved, BackupHistoryChapterIdentity.from(first).resolve(listOf(second, moved)))
    }

    @Test
    fun `duplicate release requires unique exact observation`() {
        val different = first.copy(id = 2, sourceOrder = 2)
        val indistinguishable = first.copy(id = 3)
        assertEquals(first, BackupHistoryChapterIdentity.from(first).resolve(listOf(different, first)))
        assertNull(BackupHistoryChapterIdentity.from(first).resolve(listOf(first, indistinguishable)))
        assertNull(BackupHistoryChapterIdentity.from(first.copy(dateFetch = 0)).resolve(listOf(different, first)))
    }

    @Serializable
    private data class LegacyHistory(
        @ProtoNumber(1) val url: String,
        @ProtoNumber(2) val lastRead: Long,
        @ProtoNumber(3) val readDuration: Long = 0,
        @ProtoNumber(600) val readingSessions: List<BackupReadingSession> = emptyList(),
    )

    @Test
    fun `history identity extension is backward compatible on protobuf wire`() {
        val old = LegacyHistory("/same", 100, 20, listOf(BackupReadingSession("fixture", 100, 20)))
        val decoded = ProtoBuf.decodeFromByteArray(BackupHistory.serializer(), ProtoBuf.encodeToByteArray(LegacyHistory.serializer(), old))
        assertNull(decoded.chapterIdentity)
        assertEquals(old.readingSessions, decoded.readingSessions)
        val extended = decoded.copy(chapterIdentity = BackupHistoryChapterIdentity.from(first))
        val bytes = ProtoBuf.encodeToByteArray(BackupHistory.serializer(), extended)
        assertEquals(extended, ProtoBuf.decodeFromByteArray(BackupHistory.serializer(), bytes))
        assertEquals(old, ProtoBuf.decodeFromByteArray(LegacyHistory.serializer(), bytes))
    }

    @Test
    fun `unrelated release must not receive history`() {
        assertNull(BackupHistoryChapterIdentity.from(first).resolve(listOf(second)))
    }
}
