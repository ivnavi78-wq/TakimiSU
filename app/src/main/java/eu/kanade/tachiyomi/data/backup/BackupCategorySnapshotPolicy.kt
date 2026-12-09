package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga

/** Preserve native IDs and orders; never infer category identity from position. */
internal object BackupCategorySnapshotPolicy {
    data class Definition(val id: Long, val name: String, val order: Long, val flags: Long, val hidden: Boolean)

    private fun definition(category: BackupCategory) =
        Definition(category.id, category.name, category.order, category.flags, category.hidden)

    fun stamp(categories: List<BackupCategory>): List<Definition> =
        categories.map(::definition).sortedWith(compareBy<Definition> { it.id }.thenBy { it.name }.thenBy { it.order })

    /** Exact duplicate definitions are harmless; conflicting names must not create duplicate rows. */
    fun distinctDefinitions(categories: List<BackupCategory>): List<BackupCategory> {
        val byName = linkedMapOf<String, BackupCategory>()
        for (category in categories) {
            val previous = byName.putIfAbsent(category.name, category)
            check(previous == null || definition(previous) == definition(category)) { "Conflicting backup category definitions" }
        }
        return byName.values.toList()
    }

    fun validateLinks(
        categories: List<BackupCategory>,
        mangas: List<BackupManga>,
        checkCancelled: () -> Unit = {},
    ) {
        LinkValidator(categories).validate(mangas, checkCancelled)
    }

    class LinkValidator(categories: List<BackupCategory>) {
        private val byOrder = distinctDefinitions(categories).groupBy { it.order }

        fun validate(mangas: List<BackupManga>, checkCancelled: () -> Unit = {}) {
            for (manga in mangas) {
                checkCancelled()
                for (order in manga.categories) {
                    if (order == -1L && order !in byOrder) continue // implicit default
                    check(byOrder[order]?.size == 1) { "Unresolved or ambiguous backup category order" }
                }
            }
            checkCancelled()
        }
    }
}
