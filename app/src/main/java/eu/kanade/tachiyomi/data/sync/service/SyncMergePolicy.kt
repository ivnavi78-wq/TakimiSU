package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference

internal object SyncMergePolicy {
    /** A shared key must not cause both copies to disappear. No reliable preference clock exists. */
    fun mergePreferences(local: List<BackupPreference>, remote: List<BackupPreference>): List<BackupPreference> =
        (remote + local).associateBy { it.key }.values.toList()

    /** Snapshot durations are cumulative, not independent sessions. Never add snapshots together. */
    fun mergeHistory(local: List<BackupHistory>, remote: List<BackupHistory>): List<BackupHistory> {
        val sessions = (local + remote).flatMap { history ->
            history.readingSessions.map { history.url to it }
        }
        sessions.groupBy { it.second.id }.values.forEach { copies ->
            check(copies.distinct().size == 1) { "Conflicting reading session" }
        }
        return (local + remote).groupBy { it.url }.map { (url, copies) ->
            BackupHistory(
                url = url,
                lastRead = copies.maxOf { it.lastRead },
                readDuration = copies.maxOf { it.readDuration },
                readingSessions = copies.flatMap { it.readingSessions }.distinct(),
            )
        }
    }

    /** A newer version can represent an intentional unread/reset. On tied versions preserve progress. */
    fun mergeChapter(local: BackupChapter, remote: BackupChapter, preferRemoteOrder: Boolean): BackupChapter {
        val winner = if (local.version >= remote.version) local else remote
        val tied = local.version == remote.version
        return BackupChapter(
            url = winner.url,
            name = winner.name,
            scanlator = winner.scanlator,
            read = if (tied) local.read || remote.read else winner.read,
            bookmark = local.bookmark || remote.bookmark,
            lastPageRead = if (tied) maxOf(local.lastPageRead, remote.lastPageRead) else winner.lastPageRead,
            dateFetch = winner.dateFetch,
            dateUpload = winner.dateUpload,
            chapterNumber = winner.chapterNumber,
            sourceOrder = if (preferRemoteOrder) remote.sourceOrder else winner.sourceOrder,
            lastModifiedAt = winner.lastModifiedAt,
            version = winner.version,
            memo = winner.memo.copyOf(),
        )
    }
}
