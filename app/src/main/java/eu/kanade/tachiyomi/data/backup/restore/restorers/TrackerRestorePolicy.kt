package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import tachiyomi.domain.track.model.Track

internal object TrackerRestorePolicy {
    fun validate(tracks: List<BackupTracking>) {
        check(tracks.distinctBy { it.syncId }.size == tracks.size) { "Duplicate tracker identity" }
        check(tracks.all { it.lastChapterRead.isFinite() && it.lastChapterRead >= 0F }) {
            "Invalid tracker progress"
        }
    }

    fun requireSameBinding(local: Track, incoming: Track) {
        check(local.trackerId == incoming.trackerId && local.remoteId == incoming.remoteId) {
            "Conflicting tracker binding"
        }
        // An unknown media ID is not sufficient proof of a shared binding.
        check(
            local.remoteId != 0L ||
                (local.remoteUrl.isNotBlank() && local.remoteUrl == incoming.remoteUrl),
        ) {
            "Unverified tracker binding"
        }
    }

    /** The local binding and its account-specific library ID must not be overwritten. */
    fun mergeExisting(local: Track, incoming: Track): Track {
        requireSameBinding(local, incoming)
        check(
            local.lastChapterRead.isFinite() && local.lastChapterRead >= 0.0 &&
                incoming.lastChapterRead.isFinite() && incoming.lastChapterRead >= 0.0,
        ) {
            "Invalid tracker progress"
        }
        return local.copy(lastChapterRead = maxOf(local.lastChapterRead, incoming.lastChapterRead))
    }

    /** Keep the preferred metadata only after verifying that both copies refer to the same media. */
    fun mergeSnapshots(preferred: List<BackupTracking>, other: List<BackupTracking>): List<BackupTracking> {
        validate(preferred)
        validate(other)
        val result = other.associateBy { it.syncId }.toMutableMap()
        for (track in preferred) {
            val existing = result[track.syncId]
            result[track.syncId] = if (existing == null) {
                track.copy()
            } else {
                requireSameBinding(track.getTrackImpl(), existing.getTrackImpl())
                track.copy(lastChapterRead = maxOf(track.lastChapterRead, existing.lastChapterRead))
            }
        }
        return result.values.map { it.copy() }
    }
}
