package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy

internal object SyncSnapshotPolicy {
    class InvalidSnapshot(val reason: String, val counts: Map<String, Int> = emptyMap()) : IllegalStateException("Invalid sync snapshot: $reason")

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
        var historyTitles = 0
        var historyRows = 0
        for (manga in backup.backupManga) {
            val count = manga.history.count { it.chapterIdentity != null }
            if (count > 0) {
                historyTitles++
                historyRows += count
            }
        }
        if (historyTitles > 0) {
            throw InvalidSnapshot(
                "ambiguous_history_chapter",
                mapOf("ambiguous_history_titles" to historyTitles, "ambiguous_history_rows" to historyRows),
            )
        }
        ReadingSessionRestorePolicy.validateSnapshot(backup.backupManga)
        var affectedManga = 0
        var duplicateRows = 0
        for (manga in backup.backupManga) {
            TrackerRestorePolicy.validate(manga.tracking)
            val duplicateCount = manga.chapters.size - manga.chapters.mapTo(HashSet()) { it.url }.size
            if (duplicateCount > 0) {
                affectedManga++
                duplicateRows += duplicateCount
            }
        }
        if (affectedManga > 0) {
            throw InvalidSnapshot("duplicate_chapter", mapOf("duplicate_chapter_titles" to affectedManga, "duplicate_chapter_rows" to duplicateRows))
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
