package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy

// KMK -->
/** Category order belongs to one snapshot only, including orders in removal records. */
internal class SyncLinkPolicy(private val plan: SyncCategoryPlan) {

    fun remap(target: BackupManga, source: BackupManga, original: Map<Long, BackupCategory>) {
        target.categories = plan.remapOrders(source.categories, original)
        target.categoryLinks = remapLinks(source, original)
    }

    private fun remapLinks(source: BackupManga, original: Map<Long, BackupCategory>) =
        source.categoryLinks.mapNotNull { edit ->
            plan.target(original.getValue(edit.order))?.let { edit.copy(order = it.order) }
        }

    fun mergeCategories(
        target: BackupManga,
        local: BackupManga,
        remote: BackupManga,
        localOrders: Map<Long, BackupCategory>,
        remoteOrders: Map<Long, BackupCategory>,
        legacyWinner: BackupManga?,
    ) {
        if (local.categoryLinks.isEmpty() && remote.categoryLinks.isEmpty() && legacyWinner != null) {
            remap(target, legacyWinner, if (legacyWinner === local) localOrders else remoteOrders)
            return
        }
        val active = plan.remapOrders(local.categories, localOrders).toMutableSet()
        active.addAll(plan.remapOrders(remote.categories, remoteOrders))
        val links = linkedMapOf<Long, BackupCategoryLink>()
        for (edit in remapLinks(local, localOrders) + remapLinks(remote, remoteOrders)) {
            links[edit.order] = checkNotNull(BackupLinkPolicy.category(links[edit.order], edit))
        }
        for (edit in links.values) {
            if (edit.removed) active.remove(edit.order) else active.add(edit.order)
        }
        target.categoryLinks = links.values.toList()
        target.categories = active.toList()
    }

    fun mergeTracks(target: BackupManga, preferred: BackupManga, other: BackupManga) {
        val edits = BackupLinkPolicy.mergeTrackLinks(preferred.trackLinks, other.trackLinks)
        target.trackLinks = edits
        if (edits.none { it.removed }) {
            target.tracking = TrackerRestorePolicy.mergeSnapshots(preferred.tracking, other.tracking)
            return
        }

        // Resolve explicit removals first. Two surviving live works still fail the binding check.
        val removed = edits.filter { it.removed }.mapTo(HashSet()) { it.syncId to it.mediaId }
        fun List<BackupTracking>.retained() = filterNot { (it.syncId.toLong() to it.getTrackImpl().remoteId) in removed }
        target.tracking = TrackerRestorePolicy.mergeSnapshots(preferred.tracking.retained(), other.tracking.retained())
    }
}
// KMK <--
