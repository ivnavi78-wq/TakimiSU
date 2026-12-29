package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.backupCategoryMapper
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.category.CategoryMapper
import tachiyomi.data.category.ensureLegacyCategoryIdentities
import tachiyomi.domain.category.model.Category
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
class CategoriesBackupCreator(
    private val handler: DatabaseHandler = Injekt.get(),
) {
    suspend operator fun invoke(): List<BackupCategory> = handler.await(inTransaction = true) {
        ensureLegacyCategoryIdentities()
        val identities = category_identityQueries.getLiveIdentities().executeAsList().associateBy { it.category_id }
        val categories = categoriesQueries.getCategories(CategoryMapper::mapCategory).executeAsList()
            .filterNot(Category::isSystemCategory)
            .map { category ->
                val identity = identities[category.id]
                backupCategoryMapper(category).apply {
                    if (identity != null) {
                        syncKey = identity.sync_key
                        revision = identity.revision
                    }
                }
            }
        BackupCategorySnapshotPolicy.validateIdentities(categories, emptyList())
        categories
    }
}
// KMK <--
