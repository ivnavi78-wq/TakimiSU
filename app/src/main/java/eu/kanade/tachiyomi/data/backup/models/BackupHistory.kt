package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.History
import java.util.Date

@Serializable
data class BackupReadingSession(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val endedAtMillis: Long,
    @ProtoNumber(3) val durationMillis: Long,
)

/** Optional disambiguation for native backups of chapters sharing a URL.
 * No database ID is used as a cross-device identity.
 */
@Serializable
data class BackupHistoryChapterIdentity(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val scanlator: String? = null,
    @ProtoNumber(3) val number: Float,
    @ProtoNumber(4) val dateFetch: Long,
    @ProtoNumber(5) val dateUpload: Long,
    @ProtoNumber(6) val sourceOrder: Long,
) {
    fun matchesRelease(chapter: Chapter): Boolean =
        name == chapter.name && scanlator?.ifBlank { null } == chapter.scanlator?.ifBlank { null } &&
            number == chapter.chapterNumber.toFloat()

    fun sameRelease(other: BackupHistoryChapterIdentity): Boolean =
        name == other.name && scanlator?.ifBlank { null } == other.scanlator?.ifBlank { null } && number == other.number

    fun matchesExact(chapter: Chapter): Boolean =
        matchesRelease(chapter) && dateFetch > 0 && dateFetch == chapter.dateFetch &&
            dateUpload == chapter.dateUpload && sourceOrder == chapter.sourceOrder

    fun resolve(candidates: List<Chapter>): Chapter? {
        val matching = candidates.filter(::matchesRelease)
        return matching.singleOrNull() ?: matching.filter(::matchesExact).singleOrNull()
    }

    companion object {
        fun from(chapter: Chapter) = BackupHistoryChapterIdentity(
            chapter.name,
            chapter.scanlator,
            chapter.chapterNumber.toFloat(),
            chapter.dateFetch,
            chapter.dateUpload,
            chapter.sourceOrder,
        )
    }
}

@Serializable
data class BackupHistory(
    @ProtoNumber(1) var url: String,
    @ProtoNumber(2) var lastRead: Long,
    @ProtoNumber(3) var readDuration: Long = 0,
    @ProtoNumber(600) var readingSessions: List<BackupReadingSession> = emptyList(),
    @ProtoNumber(601) val chapterIdentity: BackupHistoryChapterIdentity? = null,
) {
    fun getHistoryImpl(): History {
        return History.create().copy(
            readAt = Date(lastRead),
            readDuration = readDuration,
        )
    }
}
