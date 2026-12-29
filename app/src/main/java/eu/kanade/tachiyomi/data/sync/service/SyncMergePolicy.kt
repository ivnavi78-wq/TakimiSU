package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.RestoreConflictPolicy
import tachiyomi.domain.category.model.Category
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
        // KMK --> Older archives omit category IDs. Zero always denotes the implicit system category.
        val idMap = BackupCategorySnapshotPolicy.preferenceOwners(original).values.mapNotNull { owner ->
            mergedByName[owner.name]?.id?.let { owner.id to it }
        }.toMap() + (Category.UNCATEGORIZED_ID to Category.UNCATEGORIZED_ID)
        // KMK <--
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

    // KMK -->
    fun mergeChapters(
        local: List<BackupChapter>,
        remote: List<BackupChapter>,
        splitUrls: Set<String> = SyncChapterIdentityPolicy.splitUrls(local.map { it.url }, remote.map { it.url }),
    ): List<BackupChapter> {
        val layout = SyncChapterIdentityPolicy.backupLayout(local, remote, splitUrls)
        val localByKey = local.associateBy { layout.key(it) }
        val remoteByKey = remote.associateBy { layout.key(it) }
        val repeats = local.size - localByKey.size + remote.size - remoteByKey.size
        if (repeats > 0) throw SyncSnapshotPolicy.InvalidSnapshot("duplicate_chapter", mapOf("duplicate_chapter_rows" to repeats))
        return (localByKey.keys + remoteByKey.keys).map { key ->
            val saved = localByKey[key]
            val incoming = remoteByKey[key]
            when {
                saved == null -> checkNotNull(incoming)
                incoming == null -> saved
                else -> mergeChapter(saved, incoming, local.size < remote.size)
            }
        }
    }

    /** Snapshot durations are cumulative; bind each history before merging its chapter's metadata. */
    fun mergeHistory(
        local: List<BackupHistory>,
        remote: List<BackupHistory>,
        localChapters: List<BackupChapter> = emptyList(),
        remoteChapters: List<BackupChapter> = emptyList(),
        mergedChapters: List<BackupChapter> = emptyList(),
        splitUrls: Set<String> = SyncChapterIdentityPolicy.splitUrlsForMerge(localChapters, remoteChapters, local, remote),
    ): List<BackupHistory> {
        if (local.isEmpty() && remote.isEmpty()) return emptyList()
        val layout = SyncChapterIdentityPolicy.backupLayout(localChapters, remoteChapters, splitUrls)
        val byKey = linkedMapOf<SyncChapterIdentityPolicy.Key, MutableList<BackupHistory>>()
        for ((chapters, history) in listOf(localChapters to local, remoteChapters to remote)) {
            val index = SyncChapterIdentityPolicy.HistoryIndex(chapters, layout)
            for (entry in history) byKey.getOrPut(index.key(entry)) { mutableListOf() }.add(entry)
        }
        val mergedByKey = mergedChapters.associateBy { layout.key(it) }
        check(mergedByKey.size == mergedChapters.size) { "Ambiguous merged chapter release" }
        val owners = mutableMapOf<String, Pair<SyncChapterIdentityPolicy.Key, BackupReadingSession>>()
        return byKey.map { (key, copies) ->
            val sessions = buildList {
                for (history in copies) {
                    for (session in history.readingSessions) {
                        val owner = key to session
                        val previous = owners.putIfAbsent(session.id, owner)
                        check(previous == null || previous == owner) { "Conflicting reading session" }
                        if (previous == null) add(session)
                    }
                }
            }
            BackupHistory(
                url = key.url,
                lastRead = copies.maxOf { it.lastRead },
                readDuration = copies.maxOf { it.readDuration },
                readingSessions = sessions,
                chapterIdentity = key.release?.let { release ->
                    mergedByKey[key]?.let(SyncChapterIdentityPolicy::identity) ?: SyncChapterIdentityPolicy.identity(release)
                },
            )
        }
    }
    // KMK <--

    /** A newer version can represent an intentional unread/reset. On tied versions preserve progress. */
    fun mergeChapter(local: BackupChapter, remote: BackupChapter, preferRemoteOrder: Boolean): BackupChapter {
        // KMK --> Break a metadata tie with the chapter clock, never use it to infer a bookmark deletion.
        val tied = local.version == remote.version
        val winner = if (remote.version > local.version || (tied && remote.lastModifiedAt > local.lastModifiedAt)) remote else local
        // KMK <--
        return BackupChapter(
            url = winner.url,
            name = winner.name,
            scanlator = winner.scanlator,
            read = if (tied) local.read || remote.read else winner.read,
            // KMK -->
            bookmark = RestoreConflictPolicy.syncedBookmark(
                local.bookmark,
                local.version,
                remote.bookmark,
                remote.version,
                local.bookmarkVersion,
                remote.bookmarkVersion,
            ),
            bookmarkVersion = maxOf(local.bookmarkVersion, remote.bookmarkVersion),
            // KMK <--
            lastPageRead = if (tied) maxOf(local.lastPageRead, remote.lastPageRead) else winner.lastPageRead,
            dateFetch = winner.dateFetch,
            // KMK -->
            dateUpload = RestoreConflictPolicy.publicationDate(local.dateUpload, remote.dateUpload),
            // KMK <--
            chapterNumber = winner.chapterNumber,
            sourceOrder = if (preferRemoteOrder) remote.sourceOrder else winner.sourceOrder,
            lastModifiedAt = winner.lastModifiedAt,
            version = winner.version,
            memo = winner.memo.copyOf(),
        )
    }
}
