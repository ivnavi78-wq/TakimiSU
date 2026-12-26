package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.backupSavedSearchMapper
import tachiyomi.data.Database

// KMK -->
/** Match the representation written by the native exporter, including old archives with omitted filters. */
internal fun BackupSavedSearch.storageKey(sourceId: Long = source) = copy(
    source = sourceId,
    query = query.ifBlank { "" },
    filterList = filterList.ifBlank { "[]" },
)

/** One index per transaction. Newly inserted searches must also be visible to subsequent feeds. */
internal class SavedSearchRestorer(private val db: Database) {
    private val ids = mutableMapOf<BackupSavedSearch, Long>()

    init {
        db.saved_searchQueries.selectAll().executeAsList().forEach { row ->
            val search = backupSavedSearchMapper(row._id, row.source, row.name, row.query, row.filters_json)
            ids.putIfAbsent(search.storageKey(), row._id)
        }
    }

    fun getOrInsert(search: BackupSavedSearch): Long = ids.getOrPut(search) {
        db.saved_searchQueries.insert(
            source = search.source,
            name = search.name,
            query = search.query.takeUnless { it.isBlank() },
            filtersJson = search.filterList.takeUnless { it == "[]" },
        )
        db.saved_searchQueries.selectLastInsertedRowId().executeAsOne()
    }
}
// KMK <--
