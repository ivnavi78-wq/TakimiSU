package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.history.model.History
import java.util.Date

@Serializable
data class BackupReadingSession(
    @ProtoNumber(1) val id: String,
    @ProtoNumber(2) val endedAtMillis: Long,
    @ProtoNumber(3) val durationMillis: Long,
)

@Serializable
data class BackupHistory(
    @ProtoNumber(1) var url: String,
    @ProtoNumber(2) var lastRead: Long,
    @ProtoNumber(3) var readDuration: Long = 0,
    @ProtoNumber(600) var readingSessions: List<BackupReadingSession> = emptyList(),
) {
    fun getHistoryImpl(): History {
        return History.create().copy(
            readAt = Date(lastRead),
            readDuration = readDuration,
        )
    }
}
