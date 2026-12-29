package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy

// KMK -->
/** Category order belongs to one snapshot only, including orders in removal records. */
internal class SyncLinkPolicy(mergedCategories: List<BackupCategory>) {
    private val byName = mergedCategories.associateBy { it.name }

    fun remap(target: BackupManga, source: BackupManga, original: Map<Long, BackupCategory>) {
        target.categories = SyncMergePolicy.remapCategoryOrders(source.categories, original, byName)
        target.categoryLinks = remapLinks(source, original)
    }

    private fun remapLinks(source: BackupManga, original: Map<Long, BackupCategory>) =
        source.categoryLinks.map { it.copy(order = byName.getValue(original.getValue(it.order).name).order) }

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
        val active = SyncMergePolicy.remapCategoryOrders(local.categories, localOrders, byName).toMutableSet()
        active.addAll(SyncMergePolicy.remapCategoryOrders(remote.categories, remoteOrders, byName))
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
        // Validate both live bindings before resolving edits. Never merge progress across media.
        val tracks = TrackerRestorePolicy.mergeSnapshots(preferred.tracking, other.tracking)
        if (preferred.trackLinks.isEmpty() && other.trackLinks.isEmpty()) {
            target.tracking = tracks
            return
        }
        val active = tracks.associateBy { it.syncId.toLong() }.toMutableMap()
        val left = preferred.trackLinks.associateBy { it.syncId }
        val right = other.trackLinks.associateBy { it.syncId }
        target.trackLinks = (left.keys + right.keys).mapNotNull { id ->
            val media = active[id]?.getTrackImpl()?.remoteId
            val edit = BackupLinkPolicy.track(left[id], right[id], media)
            if (edit?.removed == true) active.remove(id)
            edit
        }
        target.tracking = active.values.toList()
    }
}
// KMK <--
