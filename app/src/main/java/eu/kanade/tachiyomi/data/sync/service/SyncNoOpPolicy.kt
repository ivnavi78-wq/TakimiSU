package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy
import tachiyomi.domain.track.model.Track

/** Conservative no-op detection. Missing evidence must retain the restore path. */
internal object SyncNoOpPolicy {
    // KMK -->
    fun historyAlreadyApplied(
        local: List<BackupHistory>?,
        incoming: List<BackupHistory>,
        chaptersSelected: Boolean = true,
    ): Boolean {
        if (incoming.isEmpty()) return true
        if (local == null) return false
        // Without the full list of chapters we cannot validate a shared release against every sibling.
        // Keep those rows on the restore path, even when the recorded progress happens to match.
        if (!chaptersSelected && incoming.any { it.chapterIdentity != null }) return false
        // Fetch timestamps/order are device-local metadata, not a reading-history identity.
        // A missing release must keep the restore path when either snapshot supplies one.
        fun key(history: BackupHistory) = SyncChapterIdentityPolicy.Key(
            history.url,
            history.chapterIdentity?.let(SyncChapterIdentityPolicy::release),
        )
        val byChapter = local.associateBy(::key)
        if (byChapter.size != local.size) return false
        val seen = HashSet<SyncChapterIdentityPolicy.Key>()
        // KMK <--
        return incoming.all { remote ->
            // KMK -->
            val identity = key(remote)
            if (!seen.add(identity)) return@all false
            val saved = byChapter[identity] ?: return@all false
            // KMK <--
            if (saved.lastRead < 0 || saved.readDuration < 0 || remote.lastRead < 0 || remote.readDuration < 0) return@all false
            if (saved.lastRead < remote.lastRead || saved.readDuration < remote.readDuration) return@all false
            // Zero also represents a legacy null/reset timestamp. Preserve the restore path.
            if (saved.lastRead == 0L) return@all false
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
