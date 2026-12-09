package mihon.domain.migration.usecases

import tachiyomi.domain.manga.model.Manga

/**
 * Optimistic guard for library ownership. Not a revision counter: the database
 * favorite clock is second-resolution and cannot prove absence of same-second ABA.
 */
internal data class MigrationLibraryStamp(
    val id: Long,
    val source: Long,
    val url: String,
    val favorite: Boolean,
    val dateAdded: Long,
    val favoriteModifiedAt: Long?,
)

internal fun Manga.migrationLibraryStamp(): MigrationLibraryStamp =
    MigrationLibraryStamp(id, source, url, favorite, dateAdded, favoriteModifiedAt)
