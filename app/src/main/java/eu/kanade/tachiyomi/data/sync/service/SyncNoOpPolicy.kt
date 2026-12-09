package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy
import tachiyomi.domain.track.model.Track

/** Conservative no-op detection. Missing evidence must retain the restore path. */
internal object SyncNoOpPolicy {
    fun historyAlreadyApplied(local: List<BackupHistory>?, incoming: List<BackupHistory>): Boolean {
        if (incoming.isEmpty()) return true
        if (local == null || local.distinctBy { it.url }.size != local.size ||
            incoming.distinctBy { it.url }.size != incoming.size
        ) return false
        val byUrl = local.associateBy { it.url }
        return incoming.all { remote ->
            val saved = byUrl[remote.url] ?: return@all false
            if (saved.lastRead < 0 || saved.readDuration < 0 || remote.lastRead < 0 || remote.readDuration < 0) return@all false
            if (saved.lastRead < remote.lastRead || saved.readDuration < remote.readDuration) return@all false
            // A zero timestamp with sessions may require reset/repair; do not skip.
            if (saved.lastRead == 0L && (saved.readingSessions.isNotEmpty() || remote.readingSessions.isNotEmpty())) return@all false
            val sessions = saved.readingSessions.associateBy { it.id }
            if (sessions.size != saved.readingSessions.size) return@all false
            var recorded = 0L
            for (session in saved.readingSessions) {
                if (session.durationMillis <= 0 || session.durationMillis > Long.MAX_VALUE - recorded) return@all false
                recorded += session.durationMillis
            }
            saved.readDuration >= recorded && remote.readingSessions.all { sessions[it.id] == it }
        }
    }

    fun tracksAlreadyApplied(local: List<Track>, incoming: List<BackupTracking>): Boolean {
        TrackerRestorePolicy.validate(incoming)
        val byId = local.associateBy { it.trackerId }
        check(byId.size == local.size) { "Ambiguous local tracker identity" }
        return incoming.all { backup ->
            val track = backup.getTrackImpl()
            val saved = byId[track.trackerId] ?: return@all false
            TrackerRestorePolicy.mergeExisting(saved, track) == saved
        }
    }
}
