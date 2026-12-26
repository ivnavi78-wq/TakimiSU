package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.backupFeedMapper
import exh.EXHMigrations
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
class FeedRestorer(
    private val handler: DatabaseHandler = Injekt.get(),
) {
    suspend fun restoreFeeds(backupFeeds: List<BackupFeed>, backupSavedSearches: List<BackupSavedSearch> = emptyList()) {
        if (backupFeeds.isEmpty() && backupSavedSearches.isEmpty()) return

        // The two lists represent one selectable section. A failed feed must roll back its searches too.
        handler.await(inTransaction = true) {
            val searches = SavedSearchRestorer(this)
            for (search in backupSavedSearches) {
                currentCoroutineContext().ensureActive()
                searches.getOrInsert(EXHMigrations.migrateBackupSavedSearch(search).storageKey())
            }
            if (backupFeeds.isEmpty()) return@await
            val existing = feed_saved_searchQueries.selectAllFeedWithSavedSearch(backupFeedMapper)
                .executeAsList()
                .mapTo(mutableSetOf()) { it.storageKey() }

            for (raw in backupFeeds) {
                currentCoroutineContext().ensureActive()
                // A source's default feed, saved searches and local feeds have independent identities.
                val feed = EXHMigrations.migrateBackupFeed(raw).storageKey()
                if (!existing.add(feed)) continue
                feed_saved_searchQueries.insert(
                    sourceId = feed.source,
                    savedSearch = feed.savedSearch?.let(searches::getOrInsert),
                    global = feed.global,
                )
            }
            currentCoroutineContext().ensureActive()
        }
    }

    private fun BackupFeed.storageKey() = copy(savedSearch = savedSearch?.storageKey(source))
}
// KMK <--
