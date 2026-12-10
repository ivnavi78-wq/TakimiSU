package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
/** URL identifies ordinary chapters; distinct releases disambiguate a shared URL. */
internal object SyncChapterIdentityPolicy {
    data class Release(val name: String, val scanlator: String?, val number: Float)

    data class Key(val url: String, val release: Release? = null)

    fun release(chapter: BackupChapter) = Release(chapter.name, chapter.scanlator?.ifBlank { null }, chapter.chapterNumber)

    fun release(chapter: Chapter) = Release(chapter.name, chapter.scanlator?.ifBlank { null }, chapter.chapterNumber.toFloat())

    fun release(identity: BackupHistoryChapterIdentity) = Release(identity.name, identity.scanlator?.ifBlank { null }, identity.number)

    fun splitUrls(localUrls: List<String>, remoteUrls: List<String> = emptyList()): Set<String> = buildSet {
        for (urls in listOf(localUrls, remoteUrls)) {
            val seen = HashSet<String>()
            for (url in urls) if (!seen.add(url)) add(url)
        }
    }

    fun key(url: String, name: String, scanlator: String?, number: Float, splitUrls: Set<String>) =
        Key(url, if (url in splitUrls) Release(name, scanlator?.ifBlank { null }, number) else null)

    fun key(chapter: BackupChapter, splitUrls: Set<String>) = key(chapter.url, chapter.name, chapter.scanlator, chapter.chapterNumber, splitUrls)

    fun key(chapter: Chapter, splitUrls: Set<String>) = key(chapter.url, chapter.name, chapter.scanlator, chapter.chapterNumber.toFloat(), splitUrls)

    /** Unselected chapter siblings must not make a history-only export look unambiguous. */
    fun unresolvedHistoryCount(history: List<BackupHistory>, actualChapters: List<Key>): Int {
        val counts = actualChapters.groupingBy { it }.eachCount()
        return history.count { row ->
            row.chapterIdentity?.let { counts[Key(row.url, release(it))] != 1 } == true
        }
    }

    fun splitUrlsForMerge(
        localChapters: List<BackupChapter>,
        remoteChapters: List<BackupChapter> = emptyList(),
        localHistory: List<BackupHistory> = emptyList(),
        remoteHistory: List<BackupHistory> = emptyList(),
    ): Set<String> = buildSet {
        addAll(splitUrls(localChapters.map { it.url }, remoteChapters.map { it.url }))
        // History can be selected without chapters. Its explicit release must survive that exchange.
        for ((chapters, history) in listOf(localChapters to localHistory, remoteChapters to remoteHistory)) {
            if (history.none { it.chapterIdentity != null }) continue
            val chapterUrls = chapters.mapTo(HashSet()) { it.url }
            for (entry in history) if (entry.chapterIdentity != null && entry.url !in chapterUrls) add(entry.url)
        }
    }

    fun identity(chapter: BackupChapter) = BackupHistoryChapterIdentity(
        chapter.name,
        chapter.scanlator,
        chapter.chapterNumber,
        chapter.dateFetch,
        chapter.dateUpload,
        chapter.sourceOrder,
    )

    fun identity(release: Release) = BackupHistoryChapterIdentity(
        release.name,
        release.scanlator,
        release.number,
        0L,
        0L,
        0L,
    )

    /** Resolve on the originating snapshot before following its chapter into the merged snapshot. */
    class HistoryIndex(chapters: List<BackupChapter>, private val splitUrls: Set<String>) {
        private val byUrl = chapters.groupBy { it.url }

        fun key(history: BackupHistory): Key {
            val candidates = byUrl[history.url].orEmpty()
            val identity = history.chapterIdentity
            val chapter = when {
                identity != null && candidates.isNotEmpty() -> candidates.singleOrNull { release(it) == release(identity) }
                    ?: throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter")
                candidates.size == 1 -> candidates.single()
                candidates.size > 1 -> throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter")
                else -> null
            }
            if (chapter != null) return SyncChapterIdentityPolicy.key(chapter, splitUrls)
            if (history.url !in splitUrls) return Key(history.url)
            return Key(
                history.url,
                identity?.let(::release) ?: throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter"),
            )
        }
    }
}
// KMK <--
