package tachiyomi.data.category

import tachiyomi.data.Database
import java.util.UUID

// KMK -->
/** Older peers knew a shelf only by its exact, case-sensitive name. */
fun legacyCategoryKey(name: String): String =
    UUID.nameUUIDFromBytes("TakimiSU:legacy-category:$name".toByteArray()).toString().replace("-", "")

/** Run in the writer transaction, before changing a legacy name or taking a snapshot. */
fun Database.ensureLegacyCategoryIdentities() {
    val queries = category_identityQueries
    for (category in queries.getLegacyCategories().executeAsList()) {
        queries.claimLegacyIdentity(legacyCategoryKey(category.name), category.id)
        // A duplicate name or a deletion already owns this key. Never take it over.
        queries.ensureIdentity(category.id)
    }
}
// KMK <--
