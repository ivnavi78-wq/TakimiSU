package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.RestoreConflictPolicy
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences

internal object SyncMergePolicy {
    /** A shared key must not cause both copies to disappear. No reliable preference clock exists. */
    fun mergePreferences(local: List<BackupPreference>, remote: List<BackupPreference>): List<BackupPreference> =
        (remote + local).associateBy { it.key }.values.toList()

    /** Category orders are snapshot-local references, not globally unique IDs. */
    fun mergeCategories(local: List<BackupCategory>, remote: List<BackupCategory>): List<BackupCategory> {
        for (categories in listOf(local, remote)) {
            check(
                categories.map { it.name }.distinct().size == categories.size &&
                    categories.map { it.order }.distinct().size == categories.size,
            ) { "Ambiguous category mapping" }
        }
        return (local.sortedBy { it.order } + remote.sortedBy { it.order })
            .distinctBy { it.name }
            .mapIndexed { index, category ->
                BackupCategory(category.name, index.toLong(), index.toLong() + 1L, category.flags, category.hidden)
            }
    }

    fun remapCategoryOrders(
        orders: List<Long>,
        original: Map<Long, BackupCategory>,
        merged: Map<String, BackupCategory>,
    ): List<Long> = orders.mapNotNull { order ->
        // Older snapshots could include the implicit system category (-1).
        if (order == -1L && order !in original) return@mapNotNull null
        val category = checkNotNull(original[order]) { "Unresolved sync category" }
        checkNotNull(merged[category.name]) { "Unresolved merged category" }.order
    }.distinct()

    fun remapCategoryPreferences(
        preferences: List<BackupPreference>,
        original: List<BackupCategory>,
        merged: List<BackupCategory>,
    ): List<BackupPreference> {
        val mergedByName = merged.associateBy { it.name }
        val idMap = original.groupBy { it.id }.mapNotNull { (id, values) ->
            values.singleOrNull()?.let { mergedByName[it.name]?.id }?.let { id to it }
        }.toMap()
        val keys = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys
        return preferences.mapNotNull { pref ->
            if (pref.key !in keys) return@mapNotNull pref
            when (val value = pref.value) {
                is IntPreferenceValue -> {
                    if (value.value < 0) {
                        pref
                    } else {
                        idMap[value.value.toLong()]?.let { pref.copy(value = IntPreferenceValue(it.toInt())) }
                    }
                }
                is StringSetPreferenceValue -> {
                    val mapped = value.value.mapNotNull { id -> id.toLongOrNull()?.let(idMap::get)?.toString() }.toSet()
                    if (mapped.size == value.value.size) pref.copy(value = StringSetPreferenceValue(mapped)) else null
                }
                else -> null
            }
        }
    }

    /** Snapshot durations are cumulative, not independent sessions. Never add snapshots together. */
    fun mergeHistory(local: List<BackupHistory>, remote: List<BackupHistory>): List<BackupHistory> {
        val sessions = (local + remote).flatMap { history ->
            history.readingSessions.map { history.url to it }
        }
        sessions.groupBy { it.second.id }.values.forEach { copies ->
            check(copies.distinct().size == 1) { "Conflicting reading session" }
        }
        return (local + remote).groupBy { it.url }.map { (url, copies) ->
            BackupHistory(
                url = url,
                lastRead = copies.maxOf { it.lastRead },
                readDuration = copies.maxOf { it.readDuration },
                readingSessions = copies.flatMap { it.readingSessions }.distinct(),
            )
        }
    }

    /** A newer version can represent an intentional unread/reset. On tied versions preserve progress. */
    fun mergeChapter(local: BackupChapter, remote: BackupChapter, preferRemoteOrder: Boolean): BackupChapter {
        val winner = if (local.version >= remote.version) local else remote
        val tied = local.version == remote.version
        return BackupChapter(
            url = winner.url,
            name = winner.name,
            scanlator = winner.scanlator,
            read = if (tied) local.read || remote.read else winner.read,
            bookmark = RestoreConflictPolicy.syncedBookmark(local.bookmark, local.version, remote.bookmark, remote.version),
            lastPageRead = if (tied) maxOf(local.lastPageRead, remote.lastPageRead) else winner.lastPageRead,
            dateFetch = winner.dateFetch,
            dateUpload = winner.dateUpload,
            chapterNumber = winner.chapterNumber,
            sourceOrder = if (preferRemoteOrder) remote.sourceOrder else winner.sourceOrder,
            lastModifiedAt = winner.lastModifiedAt,
            version = winner.version,
            memo = winner.memo.copyOf(),
        )
    }
}
