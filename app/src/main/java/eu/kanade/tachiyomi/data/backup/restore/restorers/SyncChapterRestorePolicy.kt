package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.sync.service.SyncChapterIdentityPolicy
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
/** Keep a sync history row attached to the chapter that was actually matched or inserted. */
internal object SyncChapterRestorePolicy {
    data class RestoredChapter(val incoming: Chapter, val localId: Long)

    fun match(incoming: List<Chapter>, local: List<Chapter>): List<Pair<Chapter, Chapter?>> {
        val layout = SyncChapterIdentityPolicy.localLayout(local, incoming)
        val localByKey = local.associateBy { layout.key(it) }
        val incomingKeys = incoming.map { layout.key(it) }
        check(localByKey.size == local.size && incomingKeys.distinct().size == incoming.size) {
            "Ambiguous sync chapter release"
        }
        return incoming.zip(incomingKeys).map { (chapter, key) -> chapter to localByKey[key] }
    }

    /** Apply the selected release as well as its state, so later duplicate-URL syncs keep the same owner. */
    fun merge(incoming: Chapter, local: Chapter): Chapter {
        val winner = if (local.version > incoming.version) local else incoming
        val tied = local.version == incoming.version
        return local.copy(
            name = winner.name,
            scanlator = winner.scanlator,
            chapterNumber = winner.chapterNumber,
            bookmark = RestoreConflictPolicy.syncedBookmark(
                local.bookmark,
                local.version,
                incoming.bookmark,
                incoming.version,
                local.bookmarkVersion,
                incoming.bookmarkVersion,
            ),
            bookmarkVersion = maxOf(local.bookmarkVersion, incoming.bookmarkVersion),
            read = if (tied) incoming.read || local.read else winner.read,
            lastPageRead = if (tied) maxOf(incoming.lastPageRead, local.lastPageRead) else winner.lastPageRead,
            version = maxOf(incoming.version, local.version),
            memo = winner.memo,
            sourceOrder = maxOf(incoming.sourceOrder, local.sourceOrder),
            dateUpload = RestoreConflictPolicy.publicationDate(incoming.dateUpload, local.dateUpload),
        )
    }

    /** [imported] and [local] contain only chapters with [history]'s URL. */
    fun historyTarget(history: BackupHistory, imported: List<RestoredChapter>, local: List<Chapter>): Long? {
        val identity = history.chapterIdentity
        if (identity == null) {
            check(imported.size <= 1) { "Ambiguous imported history chapter" }
            imported.singleOrNull()?.let { return it.localId }
            check(local.size <= 1) { "Ambiguous local history chapter" }
            return local.singleOrNull()?.id
        }

        val release = SyncChapterIdentityPolicy.release(identity)
        val importedMatches = imported.filter { SyncChapterIdentityPolicy.release(it.incoming) == release }
        if (importedMatches.size > 1) {
            return importedMatches.singleOrNull { identity.dateUpload > 0 && it.incoming.dateUpload == identity.dateUpload }?.localId
                ?: error("Ambiguous imported history release")
        }
        importedMatches.singleOrNull()?.let { return it.localId }
        check(imported.isEmpty()) { "Unresolved imported history release" }

        // History-only sync has no imported chapter rows. Resolve its explicit release locally.
        val localMatches = local.filter { SyncChapterIdentityPolicy.release(it) == release }
        if (localMatches.size > 1) {
            return localMatches.singleOrNull { identity.dateUpload > 0 && it.dateUpload == identity.dateUpload }?.id
                ?: error("Ambiguous local history release")
        }
        check(local.isEmpty() || localMatches.isNotEmpty()) {
            "Unresolved local history release"
        }
        return localMatches.singleOrNull()?.id
    }
}
// KMK <--
