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
    ): Categories {
        // An old, nonempty assignment list was a replacement. An empty one could mean an omitted section.
        if (localLinks.isEmpty() && incomingLinks.isEmpty()) {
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

    data class Binding(val track: Track?, val link: BackupTrackLink?)

    fun binding(
        current: Track?,
        localLink: BackupTrackLink?,
        incoming: Track?,
        incomingLink: BackupTrackLink?,
        isSync: Boolean,
    ): Binding {
        // An archive can seed removals on a new device but cannot disconnect an existing account.
        if (!isSync && current != null && incomingLink?.removed == true) return Binding(current, localLink)
        val track = when {
            current == null -> incoming
            incoming == null -> current
            else -> TrackerRestorePolicy.mergeExisting(current, incoming)
        }
        val chosen = BackupLinkPolicy.track(localLink, incomingLink, track?.remoteId)
        check(track == null || chosen == null || chosen.mediaId == track.remoteId) { "Conflicting tracker link" }
        return Binding(track.takeUnless { chosen?.removed == true }, chosen)
    }
}
// KMK <--
