package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class CategoriesRestorer(
    private val handler: DatabaseHandler = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
) {

    suspend operator fun invoke(backupCategories: List<BackupCategory>) {
        if (backupCategories.isEmpty()) return
        // Resolve and insert all category definitions in the same DB transaction.
        // A failed or cancelled insert must not leave half of the new categories.
        val incoming = BackupCategorySnapshotPolicy.distinctDefinitions(backupCategories)
        val categorized = handler.await(inTransaction = true) {
            val dbCategories = getCategories.await()
            val dbCategoriesByName = dbCategories.groupBy { it.name }
            var nextOrder = dbCategories.maxOfOrNull { it.order }?.plus(1) ?: 0
            val categories = incoming.sortedBy { it.order }.map { category ->
                currentCoroutineContext().ensureActive()
                val matches = dbCategoriesByName[category.name].orEmpty()
                check(matches.size <= 1) { "Ambiguous local backup category" }
                matches.singleOrNull() ?: run {
                    val order = nextOrder++
                    categoriesQueries.insert(
                        category.name,
                        order,
                        category.flags,
                        hidden = if (category.hidden) 1L else 0L,
                    )
                    val id = categoriesQueries.selectLastInsertedRowId().executeAsOne()
                    category.toCategory(id).copy(order = order)
                }
            }
            currentCoroutineContext().ensureActive()
            (dbCategories + categories).distinctBy { it.flags }.size > 1
        }
        currentCoroutineContext().ensureActive()
        // KMK --> Do not mark this section complete while its display mode is only in memory.
        val setting = libraryPreferences.categorizedDisplaySettings()
        check(setting is AndroidPreference<Boolean> && setting.setCommitted(categorized))
        // KMK <--
    }
}
