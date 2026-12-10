package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy

internal object SyncSnapshotPolicy {
    class InvalidSnapshot(val reason: String) : IllegalStateException("Invalid sync snapshot: $reason")

    private fun validateCondition(valid: Boolean, reason: String) {
        if (!valid) throw InvalidSnapshot(reason)
    }
    /** Never silently select one row when several share an identity. */
    fun <T> uniqueMatch(matches: List<T>?): T? {
        check(matches == null || matches.size <= 1) { "Ambiguous local sync identity" }
        return matches?.singleOrNull()
    }

    /** Validate both sides, including entries with no counterpart and initial uploads. */
    fun validate(backup: Backup) {
        validateCondition(backup.backupManga.distinctBy { it.source to it.url }.size == backup.backupManga.size, "duplicate_manga")
        ReadingSessionRestorePolicy.validateSnapshot(backup.backupManga)
        for (manga in backup.backupManga) {
            TrackerRestorePolicy.validate(manga.tracking)
            validateCondition(manga.chapters.distinctBy { it.url }.size == manga.chapters.size, "duplicate_chapter")
        }
        validateCondition(
            backup.backupCategories.distinctBy { it.name }.size == backup.backupCategories.size &&
                backup.backupCategories.distinctBy { it.order }.size == backup.backupCategories.size,
            "ambiguous_category",
        )
        val categoryOrders = backup.backupCategories.map { it.order }.toHashSet()
        validateCondition(backup.backupManga.all { manga -> manga.categories.all { it == -1L || it in categoryOrders } }, "unresolved_category")
        validateCondition(
            backup.backupExtensionStores.groupBy { it.indexUrl }.values.all { copies ->
                copies.map { it.signingKey }.distinct().size == 1
            },
            "repository_key_conflict",
        )
    }
}
