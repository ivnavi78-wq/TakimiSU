package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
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

    // KMK -->
    /** Legacy archives may repeat the same local ID for several shelves. An option must never pick the last. */
    fun preferenceOwners(categories: List<BackupCategory>): Map<String, BackupCategory> =
        categories.groupBy { it.id }.mapNotNull { (id, rows) ->
            val owner = rows.distinctBy(::definition).singleOrNull() ?: return@mapNotNull null
            if (id <= 0 || owner.name.isBlank()) null else id.toString() to owner
        }.toMap()
    // KMK <--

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
                // KMK -->
                check(BackupLinkPolicy.validCategories(manga) { byOrder[it]?.size == 1 }) { "Invalid category link revision" }
                // KMK <--
                for (order in manga.categories) {
                    if (order == -1L && order !in byOrder) continue // implicit default
                    check(byOrder[order]?.size == 1) { "Unresolved or ambiguous backup category order" }
                }
            }
            checkCancelled()
        }
    }
}
