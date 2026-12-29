package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import tachiyomi.domain.category.model.Category

// KMK -->
internal object CategoryRestorePolicy {
    data class Identity(val key: String, val categoryId: Long?, val revision: Long)
    data class Update(val previous: Identity, val rename: String?, val revision: Long)
    data class Plan(
        val additions: List<BackupCategory>,
        val updates: List<Update>,
        val removals: List<Identity>,
    )

    /** Resolve the entire batch before writing. A name can move to another key within this transaction. */
    fun plan(
        incoming: List<BackupCategory>,
        removals: List<BackupCategoryRemoval>,
        isSync: Boolean,
        local: List<Category>,
        identities: List<Identity>,
    ): Plan {
        val definitions = BackupCategorySnapshotPolicy.distinctDefinitions(incoming).sortedBy { it.order }
        val byKey = identities.associateBy { it.key }
        val names = local.associateTo(HashMap()) { it.id to it.name }
        val deletes = if (isSync) {
            removals.mapNotNull { removal ->
                val previous = byKey[removal.syncKey]
                if (previous != null && previous.revision >= removal.revision) return@mapNotNull null
                previous?.categoryId?.let { id -> check(id > 0 && names.remove(id) != null) }
                Identity(removal.syncKey, previous?.categoryId, removal.revision)
            }
        } else {
            emptyList()
        }

        val updates = mutableListOf<Update>()
        val claimed = HashSet<Long>()
        val missing = definitions.filter { source ->
            val previous = byKey[source.syncKey]
            val id = previous?.categoryId ?: return@filter true
            check(id > 0 && claimed.add(id))
            val name = names.getValue(id)
            if (source.revision >= previous.revision && (isSync || source.name == name)) {
                val rename = source.name.takeIf { it != name }
                if (rename != null || source.revision != previous.revision) {
                    updates += Update(previous, rename, source.revision)
                    names[id] = source.name
                }
            }
            false
        }

        val byName = names.entries.groupBy { it.value }
        check(updates.all { it.rename == null || byName[it.rename]?.size == 1 }) { "Ambiguous category rename" }
        val reserved = byName.keys.toMutableSet()
        definitions.mapTo(reserved) { it.name }
        val additions = missing.mapNotNull { source ->
            val matches = byName[source.name].orEmpty()
            if (source.syncKey.isEmpty()) {
                check(matches.size <= 1 && matches.none { it.key in claimed }) { "Ambiguous legacy category" }
                return@mapNotNull source.takeIf { matches.isEmpty() }
            }

            val removed = byKey[source.syncKey]
            if (isSync) {
                check(removed == null || source.revision >= removed.revision) { "Stale deleted category" }
                check(matches.isEmpty()) { "Conflicting sync category" }
                return@mapNotNull source
            }

            // An explicit import may recover a deleted shelf, but must not take over another shelf's name.
            if (removed == null && matches.isEmpty()) return@mapNotNull source
            val latest = maxOf(source.revision, removed?.revision ?: 0L)
            check(latest < Long.MAX_VALUE - 1L) { "Category revision exhausted" }
            val name = if (matches.isEmpty()) source.name else BackupCategorySnapshotPolicy.reserveName(source.name, reserved)
            BackupCategory(name, source.order, source.id, source.flags, source.hidden, source.syncKey, latest + 1L)
        }
        return Plan(additions, updates, deletes)
    }
}

/** Order and ID belong to the archive. Only pre-identity archives may resolve a local shelf by name. */
internal class CategoryTargets(
    private val backup: List<BackupCategory>,
    local: List<Category>,
    private val byKey: Map<String, Long> = emptyMap(),
) {
    private val byOrder = backup.groupBy { it.order }
    private val byId = local.filterNot { it.isSystemCategory }.associateBy { it.id }
    private val byName = byId.values.groupBy { it.name }
    val isEmpty = backup.isEmpty()
    val hasIdentities = backup.any { it.syncKey.isNotEmpty() }

    fun target(source: BackupCategory): Category? = if (source.syncKey.isEmpty()) {
        byName[source.name]?.singleOrNull()
    } else {
        byId[byKey[source.syncKey]]
    }

    fun resolve(orders: List<Long>): Map<Long, Long> =
        orders.distinct().filterNot { it == -1L && it !in byOrder }.associateWith { order ->
            val source = checkNotNull(byOrder[order]?.singleOrNull()) { "Unresolved backup category" }
            checkNotNull(target(source)) { "Unresolved local category" }.id
        }

    fun portableNames(): Map<String, String> {
        if (!hasIdentities) return emptyMap()
        return backup.groupBy { it.name.trim().lowercase() }.mapValues { (_, rows) ->
            // The portable importer rejects blank names without discarding unrelated settings.
            rows.singleOrNull()?.let(::target)?.name.orEmpty()
        }
    }
}
// KMK <--
