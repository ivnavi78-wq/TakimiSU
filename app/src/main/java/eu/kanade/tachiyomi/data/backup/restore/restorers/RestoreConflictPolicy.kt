package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter

internal object RestoreConflictPolicy {
    /**
     * A locally recorded removal must not be undone by an older incoming favorite.
     * Timestamp units follow the existing favorite_modified_at protocol.
     */
    fun conflictsWithLocalRemoval(
        localFavorite: Boolean,
        localTime: Long?,
        incomingFavorite: Boolean,
        incomingTime: Long?,
    ): Boolean =
        !localFavorite && incomingFavorite && localTime != null && localTime > 0L &&
            localTime >= (incomingTime ?: 0L)

    fun favoriteTimestamp(localTime: Long?, incomingTime: Long?): Long? =
        listOfNotNull(localTime, incomingTime).maxOrNull()

    // KMK -->
    /** Old extensions use either 0 or -1 for an unknown publication date. */
    fun publicationDate(a: Long, b: Long): Long =
        if (a > 0 && b > 0) minOf(a, b) else maxOf(a, b)
    // KMK <--

    // KMK -->
    /** Only two legacy snapshots need to fall back to their shared reading and bookmark counter. */
    fun syncedBookmark(
        local: Boolean,
        localVersion: Long,
        incoming: Boolean,
        incomingVersion: Long,
        localBookmarkVersion: Long = 0L,
        incomingBookmarkVersion: Long = 0L,
    ): Boolean {
        val legacy = localBookmarkVersion == 0L && incomingBookmarkVersion == 0L
        val localRevision = if (legacy) localVersion else localBookmarkVersion
        val incomingRevision = if (legacy) incomingVersion else incomingBookmarkVersion
        return when {
            localRevision > incomingRevision -> local
            incomingRevision > localRevision -> incoming
            else -> local || incoming
        }
    }
    // KMK <--

    /** Keep the local library date unless an incoming favorite is a newer library event. */
    fun restoredDateAdded(
        localFavorite: Boolean,
        localDate: Long,
        localTime: Long?,
        incomingFavorite: Boolean,
        incomingDate: Long,
        incomingTime: Long?,
        isSync: Boolean,
    ): Long =
        if (incomingFavorite && incomingDate > 0L &&
            (!localFavorite || (isSync && (incomingTime ?: 0L) > (localTime ?: 0L)))
        ) {
            incomingDate
        } else {
            localDate
        }

    /** Refuse a partial mapping rather than deleting the user's remaining category links. */
    fun resolveCategoryIds(
        orders: List<Long>,
        backup: List<BackupCategory>,
        local: List<Category>,
    ): List<Long> {
        val byOrder = backup.groupBy { it.order }
        val byName = local.filterNot { it.isSystemCategory }.groupBy { it.name }
        return orders.distinct().mapNotNull { order ->
            if (order == -1L && order !in byOrder) return@mapNotNull null
            val source = checkNotNull(byOrder[order]?.singleOrNull()) { "Unresolved backup category" }
            val target = checkNotNull(byName[source.name]?.singleOrNull()) { "Unresolved local category" }
            target.id
        }.distinct()
    }

    // KMK -->
    /** Manual import adds progress and bookmarks while keeping the local release identity. */
    fun mergeManualProgress(incoming: Chapter, local: Chapter): Chapter =
        local.copy(
            read = incoming.read || local.read,
            bookmark = incoming.bookmark || local.bookmark,
            bookmarkVersion = manualBookmarkVersion(incoming, local),
            lastPageRead = maxOf(incoming.lastPageRead, local.lastPageRead),
            version = maxOf(incoming.version, local.version),
            memo = if (local.version >= incoming.version) local.memo else incoming.memo,
            sourceOrder = maxOf(incoming.sourceOrder, local.sourceOrder),
            dateUpload = publicationDate(incoming.dateUpload, local.dateUpload),
        )

    private fun manualBookmarkVersion(incoming: Chapter, local: Chapter): Long {
        val latest = maxOf(local.bookmarkVersion, incoming.bookmarkVersion)
        if (local.bookmark == incoming.bookmark) return latest
        if (latest == 0L) return if (incoming.bookmark) 1L else 0L

        // Re-adding a bookmark over a newer removal is a new choice. Replaying the import must keep it.
        val marked = if (local.bookmark) local else incoming
        if (marked.bookmarkVersion == latest) return latest
        require(latest < Long.MAX_VALUE - 1L) { "Bookmark revision exhausted" }
        return latest + 1L
    }
    // KMK <--
}
