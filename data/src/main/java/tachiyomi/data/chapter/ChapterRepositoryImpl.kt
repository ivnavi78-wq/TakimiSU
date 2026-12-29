package tachiyomi.data.chapter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterHistoryRelinkPolicy
import tachiyomi.domain.manga.model.Manga

class ChapterRepositoryImpl(
    private val handler: DatabaseHandler,
) : ChapterRepository {

    override suspend fun addAll(chapters: List<Chapter>): List<Chapter> {
        return try {
            handler.await(inTransaction = true) { chapters.map { insertChapter(it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    private fun Database.insertChapter(chapter: Chapter): Chapter {
        // KMK -->
        // A newly bookmarked local chapter is a change. Restore inserts the original clock directly.
        val bookmarkVersion = chapter.bookmarkVersion.coerceAtLeast(chapter.bookmark.toLong())
        // KMK <--
        chaptersQueries.insert(
            chapter.mangaId,
            chapter.url,
            chapter.name,
            chapter.scanlator,
            chapter.read,
            chapter.bookmark,
            chapter.lastPageRead,
            chapter.chapterNumber,
            chapter.sourceOrder,
            chapter.dateFetch,
            chapter.dateUpload,
            chapter.version,
            chapter.memo,
            // KMK -->
            bookmarkVersion,
            // KMK <--
        )
        val lastInsertId = chaptersQueries.selectLastInsertedRowId().executeAsOne()
        // KMK -->
        return chapter.copy(id = lastInsertId, bookmarkVersion = bookmarkVersion)
        // KMK <--
    }

    override suspend fun update(chapterUpdate: ChapterUpdate) {
        partialUpdate(listOf(chapterUpdate))
    }

    override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) {
        partialUpdate(chapterUpdates)
    }

    private suspend fun partialUpdate(chapterUpdates: List<ChapterUpdate>) {
        if (chapterUpdates.isEmpty()) return
        handler.await(inTransaction = true) {
            chapterUpdates.forEach { writeChapterUpdate(it) }
        }
    }

    private fun Database.writeChapterUpdate(chapterUpdate: ChapterUpdate) {
        chaptersQueries.update(
            mangaId = chapterUpdate.mangaId,
            url = chapterUpdate.url,
            name = chapterUpdate.name,
            scanlator = chapterUpdate.scanlator,
            read = chapterUpdate.read,
            bookmark = chapterUpdate.bookmark,
            lastPageRead = chapterUpdate.lastPageRead,
            chapterNumber = chapterUpdate.chapterNumber,
            sourceOrder = chapterUpdate.sourceOrder,
            dateFetch = chapterUpdate.dateFetch,
            dateUpload = chapterUpdate.dateUpload,
            chapterId = chapterUpdate.id,
            version = chapterUpdate.version,
            isSyncing = 0,
            memo = chapterUpdate.memo?.let(MemoColumnAdapter::encode),
            // KMK -->
            // The database advances the current clock only if the stored flag actually changes.
            bookmarkVersion = null,
            // KMK <--
        )
    }

    override suspend fun removeChaptersWithIds(chapterIds: List<Long>) {
        try {
            if (chapterIds.isEmpty()) return
            handler.await(inTransaction = true) {
                chapterIds.distinct().chunked(500).forEach { chaptersQueries.removeChaptersWithIds(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    // KMK -->
    override suspend fun applySourceRefresh(
        manga: Manga,
        expected: List<Chapter>,
        removedIds: List<Long>,
        added: List<Chapter>,
        updated: List<ChapterUpdate>,
        preserveMissingState: Boolean,
    ): List<Chapter> = handler.await(inTransaction = true) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val mangaId = manga.id
        val owner = mangasQueries.getMangaById(mangaId, MangaMapper::mapManga).executeAsOneOrNull()
        check(owner != null && owner.source == manga.source && owner.url == manga.url) { "Chapter refresh owner changed" }
        val live = chaptersQueries.getChaptersByMangaId(
            mangaId,
            0L,
            Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
            Manga.CHAPTER_SHOW_BOOKMARKED,
            ChapterMapper::mapChapter,
        ).executeAsList()
        check(live.sortedBy { it.id } == expected.sortedBy { it.id }) { "Chapter snapshot changed during refresh" }
        val expectedIds = expected.map { it.id }.toSet()
        val updateIds = updated.map { it.id }
        check(expected.all { it.mangaId == mangaId } && expectedIds.size == expected.size)
        check(removedIds.distinct().size == removedIds.size && removedIds.all { it in expectedIds })
        check(updateIds.distinct().size == updateIds.size && updateIds.all { it in expectedIds })
        val removedSet = removedIds.toSet()
        check(updateIds.none { it in removedSet })
        check(added.all { it.mangaId == mangaId } && updated.all { it.mangaId == null || it.mangaId == mangaId })

        // Insert before deleting so SQLite cannot reuse a just-deleted chapter ID
        // within this refresh. External stores may still refer to the original ID.
        val inserted = added.map {
            caller.ensureActive()
            insertChapter(it)
        }
        updated.forEach {
            caller.ensureActive()
            writeChapterUpdate(it)
        }
        // Missing rows can reflect a temporary or incomplete source response.
        // Preserve user-owned chapter state even if release metadata looks similar.
        val retainedIds = if (preserveMissingState) {
            live.asSequence().filter {
                // Preserve explicit removals too, so a stale peer cannot reinsert a bookmark.
                it.id in removedSet && (it.read || it.bookmark || it.bookmarkVersion > 0L || it.lastPageRead > 0L || it.memo.isNotEmpty())
            }.map { it.id }.toMutableSet()
        } else {
            mutableSetOf()
        }
        val relinkedIds = mutableSetOf<Long>()
        if (removedIds.any { it !in retainedIds } && inserted.isNotEmpty()) {
            val finalChapters = chaptersQueries.getChaptersByMangaId(
                mangaId,
                0L,
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                ChapterMapper::mapChapter,
            ).executeAsList().filterNot { it.id in removedSet && it.id !in retainedIds }
            val relinks = ChapterHistoryRelinkPolicy.resolve(
                expected,
                finalChapters,
                removedSet - retainedIds,
                inserted.map { it.id }.toSet(),
            )
            for ((oldId, newId) in relinks) {
                caller.ensureActive()
                historyQueries.copyHistoryForChapterRelink(newChapterId = newId, oldChapterId = oldId)
                historyQueries.moveSessionsForChapterRelink(newChapterId = newId, oldChapterId = oldId)
                historyQueries.moveResetForChapterRelink(newChapterId = newId, oldChapterId = oldId)
                relinkedIds += oldId
            }
        }
        if (preserveMissingState) {
            // Check actual history in the same transaction, not an earlier app snapshot.
            removedIds.filter { it !in relinkedIds && it !in retainedIds }.chunked(400).forEach { ids ->
                caller.ensureActive()
                retainedIds += historyQueries.getHistoryChapterIdsForRefresh(ids).executeAsList()
            }
        }
        removedIds.filterNot { it in retainedIds }.chunked(400).forEach {
            caller.ensureActive()
            chaptersQueries.removeChaptersWithIds(it)
        }
        caller.ensureActive()
        inserted
    }
    // KMK <--

    override suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    // KMK -->
    override suspend fun getReleaseDatesByMangaIds(mangaIds: List<Long>): Map<Long, List<Long>> {
        if (mangaIds.isEmpty()) return emptyMap()
        return handler.await(inTransaction = true) {
            buildMap<Long, MutableList<Long>> {
                mangaIds.distinct().chunked(500).forEach { batch ->
                    val rows = chaptersQueries.getReleaseDatesByMangaIds(batch).executeAsList()
                    rows.forEach { row -> getOrPut(row.manga_id) { mutableListOf() }.add(row.date_upload) }
                }
            }
        }
    }
    // KMK <--

    override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> {
        return handler.awaitList {
            chaptersQueries.getScanlatorsByMangaId(mangaId) { it.orEmpty() }
        }
    }

    override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return handler.subscribeToList {
            chaptersQueries.getScanlatorsByMangaId(mangaId) { it.orEmpty() }
        }
    }

    override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getBookmarkedChaptersByMangaId(
                mangaId,
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getChapterById(id: Long): Chapter? {
        return handler.awaitOneOrNull { chaptersQueries.getChapterById(id, ChapterMapper::mapChapter) }
    }

    override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean): Flow<List<Chapter>> {
        return handler.subscribeToList {
            chaptersQueries.getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? {
        return handler.awaitOneOrNull {
            chaptersQueries.getChapterByUrlAndMangaId(
                url,
                mangaId,
                ChapterMapper::mapChapter,
            )
        }
    }

    // SY -->
    override suspend fun getChapterByUrl(url: String): List<Chapter> {
        return handler.awaitList { chaptersQueries.getChapterByUrl(url, ChapterMapper::mapChapter) }
    }

    override suspend fun getMergedChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getMergedChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getMergedChapterByMangaIdAsFlow(
        mangaId: Long,
        applyFilter: Boolean,
    ): Flow<List<Chapter>> {
        return handler.subscribeToList {
            chaptersQueries.getMergedChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getScanlatorsByMergeId(mangaId: Long): List<String> {
        return handler.awaitList {
            chaptersQueries.getScanlatorsByMergeId(mangaId) { it.orEmpty() }
        }
    }

    override fun getScanlatorsByMergeIdAsFlow(mangaId: Long): Flow<List<String>> {
        return handler.subscribeToList {
            chaptersQueries.getScanlatorsByMergeId(mangaId) { it.orEmpty() }
        }
    }
    // SY <--
}
