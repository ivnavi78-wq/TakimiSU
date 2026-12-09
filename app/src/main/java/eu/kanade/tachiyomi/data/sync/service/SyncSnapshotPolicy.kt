package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy

internal object SyncSnapshotPolicy {
    /** Never silently select one row when several share an identity. */
    fun <T> uniqueMatch(matches: List<T>?): T? {
        check(matches == null || matches.size <= 1) { "Ambiguous local sync identity" }
        return matches?.singleOrNull()
    }

    /** Validate both sides, including entries with no counterpart and initial uploads. */
    fun validate(backup: Backup) {
        check(backup.backupManga.distinctBy { it.source to it.url }.size == backup.backupManga.size) {
            "Duplicate manga identity in sync snapshot"
        }
        ReadingSessionRestorePolicy.validateSnapshot(backup.backupManga)
        for (manga in backup.backupManga) {
            TrackerRestorePolicy.validate(manga.tracking)
            check(manga.chapters.distinctBy { it.url }.size == manga.chapters.size) {
                "Duplicate chapter identity in sync snapshot"
            }
        }
        check(
            backup.backupCategories.distinctBy { it.name }.size == backup.backupCategories.size &&
                backup.backupCategories.distinctBy { it.order }.size == backup.backupCategories.size,
        ) {
            "Ambiguous category mapping in sync snapshot"
        }
        val categoryOrders = backup.backupCategories.map { it.order }.toHashSet()
        check(backup.backupManga.all { manga -> manga.categories.all { it == -1L || it in categoryOrders } }) {
            "Unresolved category reference in sync snapshot"
        }
        check(
            backup.backupExtensionStores.groupBy { it.indexUrl }.values.all { copies ->
                copies.map { it.signingKey }.distinct().size == 1
            },
        ) { "Conflicting extension repository signing keys" }
    }
}
