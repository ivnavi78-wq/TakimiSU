package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
/** URL identifies ordinary chapters; distinct releases disambiguate a shared URL. */
internal object SyncChapterIdentityPolicy {
    data class Release(val name: String, val scanlator: String?, val number: Float)

    data class Key(val url: String, val release: Release? = null, val published: Long? = null)

    /** Only a source publication timestamp can split otherwise identical releases across devices. */
    class Layout(val urls: Set<String>, private val dated: Set<Key>) {
        fun key(base: Key, published: Long): Key = if (base in dated) base.copy(published = published) else base
        fun key(chapter: BackupChapter) = key(SyncChapterIdentityPolicy.key(chapter, urls), chapter.dateUpload)
        fun key(chapter: Chapter) = key(SyncChapterIdentityPolicy.key(chapter, urls), chapter.dateUpload)
    }

    fun <T> layout(
        urls: Set<String>,
        left: List<T>,
        right: List<T>,
        base: (T) -> Key,
        published: (T) -> Long,
    ): Layout {
        if (urls.isEmpty()) return Layout(urls, emptySet())
        fun groups(rows: List<T>) = rows.mapNotNull { row ->
            val key = base(row)
            if (key.url in urls) key to published(row) else null
        }.groupBy({ it.first }, { it.second })
        val a = groups(left)
        val b = groups(right)
        val dated = (a.keys + b.keys).filterTo(HashSet()) { key ->
            val first = a[key].orEmpty()
            val second = b[key].orEmpty()
            (first.size > 1 || second.size > 1) &&
                listOf(first, second).all { dates -> dates.all { it > 0 } && dates.distinct().size == dates.size } &&
                (first.containsAll(second) || second.containsAll(first))
        }
        return Layout(urls, dated)
    }

    fun backupLayout(left: List<BackupChapter>, right: List<BackupChapter> = emptyList(), urls: Set<String> = splitUrls(left.map { it.url }, right.map { it.url })) =
        layout(urls, left, right, { key(it, urls) }, { it.dateUpload })

    fun localLayout(left: List<Chapter>, right: List<Chapter>): Layout {
        val urls = splitUrls(left.map { it.url }, right.map { it.url })
        return layout(urls, left, right, { key(it, urls) }, { it.dateUpload })
    }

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
    class HistoryIndex(chapters: List<BackupChapter>, private val layout: Layout) {
        private val byUrl = chapters.groupBy { it.url }

        fun key(history: BackupHistory): Key {
            val candidates = byUrl[history.url].orEmpty()
            val identity = history.chapterIdentity
            val chapter = when {
                identity != null && candidates.isNotEmpty() -> candidates.singleOrNull {
                    layout.key(it) == layout.key(Key(history.url, release(identity)), identity.dateUpload) ||
                        (history.url !in layout.urls && candidates.size == 1 && release(it) == release(identity))
                }
                    ?: throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter")
                candidates.size == 1 -> candidates.single()
                candidates.size > 1 -> throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter")
                else -> null
            }
            if (chapter != null) return layout.key(chapter)
            if (history.url !in layout.urls) return Key(history.url)
            val known = identity ?: throw SyncSnapshotPolicy.InvalidSnapshot("ambiguous_history_chapter")
            return layout.key(Key(history.url, release(known)), known.dateUpload)
        }
    }
}
// KMK <--
