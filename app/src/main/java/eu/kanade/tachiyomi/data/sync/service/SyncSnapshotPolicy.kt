package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.restore.restorers.CustomMetadataPolicy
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

    // KMK -->
    fun requireUniqueManga(entries: List<BackupManga>) {
        validateCondition(entries.distinctBy { it.source to it.url }.size == entries.size, "duplicate_manga")
    }

    fun withoutConflicts(entries: List<BackupManga>, held: Set<Pair<Long, String>>): List<BackupManga> =
        if (held.isEmpty()) entries else entries.filterNot { (it.source to it.url) in held }

    fun duplicateChapterRows(manga: BackupManga): Int {
        val splitUrls = SyncChapterIdentityPolicy.splitUrls(manga.chapters.map { it.url })
        if (splitUrls.isEmpty()) return 0
        val layout = SyncChapterIdentityPolicy.backupLayout(manga.chapters, urls = splitUrls)
        val seen = HashSet<SyncChapterIdentityPolicy.Key>()
        return manga.chapters.count { it.url in splitUrls && !seen.add(layout.key(it)) }
    }
    // KMK <--

    /** Validate both sides, including entries with no counterpart and initial uploads. */
    fun validate(backup: Backup) {
        requireUniqueManga(backup.backupManga)
        // KMK -->
        BackupCategorySnapshotPolicy.validateIdentities(backup.backupCategories, backup.categoryRemovals)
        // KMK <--
        // KMK -->
        var affectedManga = 0
        var duplicateRows = 0
        for (manga in backup.backupManga) {
            validateCondition(CustomMetadataPolicy.valid(manga), "custom_revision")
            validateCondition(manga.chapters.all { it.hasValidBookmarkVersion() }, "bookmark_version")
            TrackerRestorePolicy.validate(manga.tracking)
            validateCondition(BackupLinkPolicy.validTracks(manga), "tracker_link_revision")
            // An old and a new reader must not resolve the same tracker row to different titles.
            @Suppress("DEPRECATION")
            validateCondition(
                manga.tracking.all { it.mediaIdInt == 0 || it.mediaId == 0L || it.mediaIdInt.toLong() == it.mediaId },
                "ambiguous_tracker_binding",
            )
            val duplicateCount = duplicateChapterRows(manga)
            if (duplicateCount > 0) {
                affectedManga++
                duplicateRows += duplicateCount
            }
        }
        if (affectedManga > 0) {
            throw InvalidSnapshot("duplicate_chapter", mapOf("duplicate_chapter_titles" to affectedManga, "duplicate_chapter_rows" to duplicateRows))
        }
        var historyTitles = 0
        var historyRows = 0
        val owners = HashMap<String, SessionOwner>()
        for (manga in backup.backupManga) {
            if (manga.history.isEmpty()) continue
            val splitUrls = SyncChapterIdentityPolicy.splitUrlsForMerge(manga.chapters, localHistory = manga.history)
            val index = SyncChapterIdentityPolicy.HistoryIndex(manga.chapters, SyncChapterIdentityPolicy.backupLayout(manga.chapters, urls = splitUrls))
            val chapterUrls = manga.chapters.mapTo(HashSet()) { it.url }
            val historyOnlyCopies = manga.history.filter { it.chapterIdentity != null && it.url !in chapterUrls }
                .groupBy { SyncChapterIdentityPolicy.Key(it.url, SyncChapterIdentityPolicy.release(checkNotNull(it.chapterIdentity))) }
            val ambiguousHistoryKeys = historyOnlyCopies.filterValues { copies ->
                copies.map { it.chapterIdentity }.distinct().size > 1
            }.keys
            var unresolved = 0
            for (history in manga.history) {
                val key = try {
                    index.key(history)
                } catch (error: InvalidSnapshot) {
                    if (error.reason != "ambiguous_history_chapter") throw error
                    unresolved++
                    continue
                }
                if (key in ambiguousHistoryKeys) {
                    unresolved++
                    continue
                }
                for (session in history.readingSessions) {
                    ReadingSessionRestorePolicy.validateSession(session)
                    val owner = SessionOwner(manga.source, manga.url, key, session)
                    val previous = owners.putIfAbsent(session.id, owner)
                    check(previous == null || previous == owner) { "Conflicting reading session identity" }
                }
            }
            if (unresolved > 0) {
                historyTitles++
                historyRows += unresolved
            }
        }
        if (historyTitles > 0) {
            throw InvalidSnapshot(
                "ambiguous_history_chapter",
                mapOf("ambiguous_history_titles" to historyTitles, "ambiguous_history_rows" to historyRows),
            )
        }
        // KMK <--
        validateCondition(
            backup.backupCategories.distinctBy { it.name }.size == backup.backupCategories.size &&
                backup.backupCategories.distinctBy { it.order }.size == backup.backupCategories.size,
            "ambiguous_category",
        )
        val categoryOrders = backup.backupCategories.map { it.order }.toHashSet()
        // KMK -->
        validateCondition(backup.backupManga.all { BackupLinkPolicy.validCategories(it, categoryOrders::contains) }, "category_link_revision")
        // KMK <--
        validateCondition(backup.backupManga.all { manga -> manga.categories.all { it == -1L || it in categoryOrders } }, "unresolved_category")
        validateCondition(
            backup.backupExtensionStores.groupBy { it.indexUrl }.values.all { copies ->
                copies.map { it.signingKey }.distinct().size == 1
            },
            "repository_key_conflict",
        )
    }

    // KMK -->
    private data class SessionOwner(
        val source: Long,
        val mangaUrl: String,
        val chapter: SyncChapterIdentityPolicy.Key,
        val session: BackupReadingSession,
    )
    // KMK <--
}
