package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import tachiyomi.domain.track.model.Track

// KMK -->
internal object LinkRestorePolicy {
    data class Categories(val active: Set<Long>, val writes: List<BackupCategoryLink>)

    /** Both snapshots use local category IDs in place of archive orders here. */
    fun categories(
        current: Set<Long>,
        localLinks: List<BackupCategoryLink>,
        incoming: Set<Long>,
        incomingLinks: List<BackupCategoryLink>,
        isSync: Boolean,
        hasIdentities: Boolean = false,
    ): Categories {
        // An old, nonempty assignment list was a replacement. An empty one could mean an omitted section.
        if ((isSync || !hasIdentities) && localLinks.isEmpty() && incomingLinks.isEmpty()) {
            return Categories(incoming.ifEmpty { current }, emptyList())
        }

        val local = localLinks.associateBy { it.order }
        val active = current.toMutableSet()
        // Unversioned additions cannot undo a recorded removal.
        incoming.filterTo(active) { local[it]?.removed != true }
        val writes = mutableListOf<BackupCategoryLink>()
        for (link in incomingLinks) {
            val id = link.order
            if (!isSync && link.removed && id in current) continue
            val previous = local[id]
            val chosen = checkNotNull(BackupLinkPolicy.category(previous, link))
            if (chosen.removed) active.remove(id) else active.add(id)
            if (chosen != previous) writes.add(chosen)
        }
        return Categories(active, writes)
    }

    data class Binding(val track: Track?, val writes: List<BackupTrackLink>)

    /** One service can retain removals for several titles, but only one active binding. */
    fun binding(
        current: Track?,
        localLinks: List<BackupTrackLink>,
        incoming: Track?,
        incomingLinks: List<BackupTrackLink>,
        isSync: Boolean,
    ): Binding {
        // Importing an archive cannot disconnect the local account. Other removals still matter.
        val edits = if (isSync || current == null) {
            incomingLinks
        } else {
            incomingLinks.filterNot { it.removed && it.mediaId == current.remoteId && it.syncId == current.trackerId }
        }
        val winners = BackupLinkPolicy.mergeTrackLinks(localLinks, edits)
        fun Track.survives() = winners.none { it.removed && it.mediaId == remoteId && it.syncId == trackerId }

        // Resolve both sides before comparing identities. Rebinding never copies progress from the old title.
        val local = current?.takeIf { it.survives() }
        val remote = incoming?.takeIf { it.survives() }
        val track = when {
            local == null -> remote
            remote == null -> local
            else -> TrackerRestorePolicy.mergeExisting(local, remote)
        }
        check(winners.all { it.removed || (track != null && it.syncId == track.trackerId && it.mediaId == track.remoteId) }) {
            "Conflicting tracker link"
        }
        val unchanged = localLinks.toHashSet()
        // Release the unique active slot before inserting a new binding, regardless of archive order.
        val (removals, additions) = winners.filterNot { it in unchanged }.partition { it.removed }
        return Binding(track, removals + additions)
    }
}
// KMK <--
