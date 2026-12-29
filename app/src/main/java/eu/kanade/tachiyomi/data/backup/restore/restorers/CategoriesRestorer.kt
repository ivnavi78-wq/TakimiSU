package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.category.ensureLegacyCategoryIdentities
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class CategoriesRestorer(
    private val handler: DatabaseHandler = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    // KMK -->
    private val deleteCategory: DeleteCategory = Injekt.get(),
    // KMK <--
) {
    // KMK -->
    suspend operator fun invoke(
        backupCategories: List<BackupCategory>,
        isSync: Boolean = false,
        removals: List<BackupCategoryRemoval> = emptyList(),
        beforeApply: suspend () -> Unit = {},
    ) {
        if (backupCategories.isEmpty() && (!isSync || removals.isEmpty())) {
            if (isSync) handler.await(inTransaction = true) { beforeApply() }
            return
        }
        BackupCategorySnapshotPolicy.validateIdentities(backupCategories, removals)
        val categorized = handler.await(inTransaction = true) {
            currentCoroutineContext().ensureActive()
            beforeApply()
            val local = getCategories.await()
            val identities = if (removals.isEmpty() && backupCategories.none { it.syncKey.isNotEmpty() }) {
                emptyList()
            } else {
                if (!isSync) ensureLegacyCategoryIdentities()
                category_identityQueries.getIdentities().executeAsList().map {
                    CategoryRestorePolicy.Identity(it.sync_key, it.category_id, it.revision)
                }
            }
            val plan = CategoryRestorePolicy.plan(backupCategories, removals, isSync, local, identities)
            for ((previous, rename, revision) in plan.updates) {
                currentCoroutineContext().ensureActive()
                val id = checkNotNull(previous.categoryId)
                if (rename != null) category_identityQueries.renameCategory(name = rename, categoryId = id)
                if (revision != previous.revision) category_identityQueries.putIdentity(previous.key, id, revision)
            }
            var nextOrder = local.maxOfOrNull { it.order }?.plus(1) ?: 0
            for (category in plan.additions) {
                currentCoroutineContext().ensureActive()
                categoriesQueries.insert(
                    category.name,
                    nextOrder++,
                    category.flags,
                    hidden = if (category.hidden) 1L else 0L,
                )
                if (category.syncKey.isNotEmpty()) {
                    val id = categoriesQueries.selectLastInsertedRowId().executeAsOne()
                    category_identityQueries.putIdentity(category.syncKey, id, category.revision)
                }
            }

            val removedIds = HashSet<Long>()
            for ((key, id, revision) in plan.removals) {
                currentCoroutineContext().ensureActive()
                if (id != null) {
                    categoriesQueries.delete(id)
                    removedIds.add(id)
                }
                category_identityQueries.putIdentity(key, null, revision)
            }
            currentCoroutineContext().ensureActive()
            val flags = local.filterNot { it.id in removedIds }.mapTo(HashSet()) { it.flags }
            plan.additions.mapTo(flags) { it.flags }
            if (removedIds.isNotEmpty()) {
                // A cancelled worker may never return to its dispatcher after committing the delete.
                transaction { afterCommit { deleteCategory.clearPreferences(removedIds) } }
            }
            flags.size > 1
        }
        currentCoroutineContext().ensureActive()
        // Do not mark this section complete while its display mode is only in memory.
        val setting = libraryPreferences.categorizedDisplaySettings()
        check(setting is AndroidPreference<Boolean> && setting.setCommitted(categorized))
    }

    internal suspend fun targets(backup: List<BackupCategory>): CategoryTargets =
        loadCategoryTargets(backup, getCategories, handler)
    // KMK <--
}

// KMK -->
internal suspend fun loadCategoryTargets(
    backup: List<BackupCategory>,
    getCategories: GetCategories,
    handler: DatabaseHandler? = null,
): CategoryTargets {
    if (backup.isEmpty()) return CategoryTargets(backup, emptyList())
    if (backup.none { it.syncKey.isNotEmpty() }) return CategoryTargets(backup, getCategories.await())
    return (handler ?: Injekt.get<DatabaseHandler>()).await(inTransaction = true) {
        val ids = category_identityQueries.getLiveIdentities().executeAsList().associate {
            it.sync_key to checkNotNull(it.category_id)
        }
        CategoryTargets(backup, getCategories.await(), ids)
    }
}
// KMK <--
