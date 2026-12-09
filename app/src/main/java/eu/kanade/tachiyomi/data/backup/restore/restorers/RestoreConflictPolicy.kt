package eu.kanade.tachiyomi.data.backup.restore.restorers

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

    /** A newer version can explicitly remove a bookmark; equal versions preserve it. */
    fun syncedBookmark(local: Boolean, localVersion: Long, incoming: Boolean, incomingVersion: Long): Boolean =
        when {
            localVersion > incomingVersion -> local
            incomingVersion > localVersion -> incoming
            else -> local || incoming
        }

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
            (!localFavorite || (isSync && (incomingTime ?: 0L) > (localTime ?: 0L)))) {
            incomingDate
        } else {
            localDate
        }

    /** A manual import is additive, not an instruction to reset current reading progress. */
    fun mergeManualProgress(incoming: Chapter, local: Chapter): Chapter =
        incoming.copy(
            read = incoming.read || local.read,
            bookmark = incoming.bookmark || local.bookmark,
            lastPageRead = maxOf(incoming.lastPageRead, local.lastPageRead),
            version = maxOf(incoming.version, local.version),
            memo = if (local.version >= incoming.version) local.memo else incoming.memo,
        )
}
