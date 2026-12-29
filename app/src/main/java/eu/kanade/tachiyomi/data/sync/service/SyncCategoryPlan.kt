package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import tachiyomi.data.category.legacyCategoryKey

// KMK -->
/** Every reference in one exchange uses the same resolution, including held titles and preferences. */
internal class SyncCategoryPlan(
    val categories: List<BackupCategory>,
    val removals: List<BackupCategoryRemoval> = emptyList(),
) {
    private val keyed = categories.filter { it.syncKey.isNotEmpty() }.associateBy { it.syncKey }
    private val byName = categories.associateBy { it.name }
    private val deleted = removals.mapTo(HashSet()) { it.syncKey }

    private val legacyKeys = HashMap<String, String>()

    fun target(original: BackupCategory): BackupCategory? {
        val key = original.syncKey.ifEmpty { legacyKeys.getOrPut(original.name) { legacyCategoryKey(original.name) } }
        if (key in deleted) return null
        val match = keyed[key] ?: if (original.syncKey.isEmpty()) byName[original.name] else null
        return checkNotNull(match) { "Unresolved merged category" }
    }

    fun remapOrders(orders: List<Long>, original: Map<Long, BackupCategory>): List<Long> =
        orders.mapNotNull { order ->
            if (order == -1L && order !in original) return@mapNotNull null
            target(checkNotNull(original[order]) { "Unresolved sync category" })?.order
        }.distinct()

    companion object {
        fun merge(
            local: List<BackupCategory>,
            remote: List<BackupCategory>,
            removals: List<BackupCategoryRemoval> = emptyList(),
        ): SyncCategoryPlan {
            for (rows in listOf(local, remote)) {
                check(rows.distinctBy { it.name }.size == rows.size && rows.distinctBy { it.order }.size == rows.size) {
                    "Ambiguous category mapping"
                }
            }
            val removed = removals.groupBy { it.syncKey }.mapValues { (_, rows) -> rows.maxBy { it.revision } }.toMutableMap()
            val ordered = local.sortedBy { it.order } + remote.sortedBy { it.order }
            val active = linkedMapOf<String, BackupCategory>()
            val knownNames = ordered.filter { it.syncKey.isNotEmpty() }.associate { it.name to it.syncKey }
            val knownKeys = ordered.mapTo(HashSet()) { it.syncKey }
            for (row in ordered) {
                // Only legacy categories lack a key. Never compare local numeric IDs between devices.
                val key = row.syncKey.ifEmpty {
                    val legacy = legacyCategoryKey(row.name)
                    if (legacy in knownKeys || legacy in removed) legacy else knownNames[row.name] ?: legacy
                }
                val old = active[key]
                if (old == null || row.revision > old.revision ||
                    (row.revision == old.revision && row.name < old.name)
                ) {
                    active[key] = row
                }
            }
            val survivors = active.filter { (key, row) ->
                val removal = removed[key] ?: return@filter true
                // Keep a simultaneous rename over a deletion at the same revision.
                if (removal.revision > row.revision) return@filter false
                removed.remove(key)
                true
            }
            val names = distinctNames(survivors)
            val definitions = survivors.entries.mapIndexed { index, (key, row) ->
                val name = names.getValue(key)
                val revision = if (name == row.name) row.revision else row.revision + 1L
                BackupCategory(name, index.toLong(), index + 1L, row.flags, row.hidden, row.syncKey, revision)
            }
            return SyncCategoryPlan(definitions, removed.values.sortedBy { it.syncKey })
        }

        /** Reserve every original name first, so a real "Reading (2)" never gets displaced. */
        private fun distinctNames(rows: Map<String, BackupCategory>): Map<String, String> {
            val names = rows.mapValues { it.value.name }.toMutableMap()
            val reserved = names.values.toHashSet()
            if (reserved.size == names.size) return names
            for ((name, copies) in rows.keys.groupBy { names.getValue(it) }) {
                if (copies.size < 2) continue
                for (key in copies.sorted().drop(1)) {
                    names[key] = BackupCategorySnapshotPolicy.reserveName(name, reserved)
                }
            }
            return names
        }
    }
}
// KMK <--
