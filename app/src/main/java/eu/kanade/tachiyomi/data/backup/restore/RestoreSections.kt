package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiPortableTachibkSnapshot
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences

// KMK -->
// Explicitly deselecting categories differs from a legacy file without a category table.
// In the latter case the built-in uncategorized shelf is still a valid reference.
private val categoryKeys = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys +
    setOf(SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY, TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, "categorized_display")

internal fun List<BackupPreference>.forRestore(options: RestoreOptions): List<BackupPreference> =
    if (options.categories) this else filterNot { it.key in categoryKeys }

internal fun TakimiPortableTachibkSnapshot.forRestore(options: RestoreOptions): TakimiPortableTachibkSnapshot {
    if (options.categories) return this
    return copy(
        mangaMeta = mangaMeta.mapNotNull {
            if (!it.freezeExempt && !it.categoryManualLocked) return@mapNotNull it
            // A category-only entry should not produce a missing-title error.
            if (it.note.isNullOrBlank() && !it.pinned && it.rating == 0 && it.radarQuery.isNullOrBlank() &&
                it.scanPreset.isNullOrBlank() && it.autoScrollSpeed == null &&
                it.scanlatorPin.isNullOrBlank() && !it.radarIgnored
            ) {
                return@mapNotNull null
            }
            it.copy(freezeExempt = false, categoryManualLocked = false)
        },
        categoryRules = emptyList(),
        radarBatchCategoryNames = emptyList(),
        frozenCategoryName = "",
        // The archive notice describes data that was never exported. It must always remain visible.
        // Keep freeze history only as input to the existing exact-membership check. That check
        // never creates a category or moves a title, and rejects mismatches with the local library.
    )
}

/** Portable settings predate sync keys and still refer to category names in this archive. */
internal fun TakimiPortableTachibkSnapshot.remapCategories(names: Map<String, String>): TakimiPortableTachibkSnapshot {
    fun resolve(name: String) = names[name.trim().lowercase()].orEmpty()
    return copy(
        categoryRules = categoryRules.map { it.copy(categoryName = resolve(it.categoryName)) },
        radarBatchCategoryNames = radarBatchCategoryNames.map(::resolve),
        frozenCategoryName = resolve(frozenCategoryName),
        frozenRecords = frozenRecords.map {
            it.copy(
                originalCategoryNames = it.originalCategoryNames.map(::resolve),
                frozenCategoryName = resolve(it.frozenCategoryName),
            )
        },
    )
}
// KMK <--
