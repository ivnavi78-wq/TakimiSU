package mihon.domain.migration.usecases

import tachiyomi.domain.manga.model.Manga

// KMK -->
/**
 * A local favorite toggle increments manga.version even when the second-resolution
 * clock and dateAdded return to their old values. Chapter and shelf writes also
 * increment it on the destination, so start checking that revision after staging.
 */
internal data class MigrationLibraryStamp(
    val id: Long,
    val source: Long,
    val url: String,
    val favorite: Boolean,
    val dateAdded: Long,
    val favoriteModifiedAt: Long?,
    val revision: Long? = null,
)

internal fun Manga.migrationLibraryStamp(stagingDestination: Boolean = false): MigrationLibraryStamp =
    MigrationLibraryStamp(id, source, url, favorite, dateAdded, favoriteModifiedAt, version.takeUnless { stagingDestination })
// KMK <--
