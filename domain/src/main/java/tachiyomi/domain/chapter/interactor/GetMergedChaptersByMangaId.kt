package tachiyomi.domain.chapter.interactor

import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.MergedMangaReference

class GetMergedChaptersByMangaId(
    private val chapterRepository: ChapterRepository,
    private val getMergedReferencesById: GetMergedReferencesById,
) {

    suspend fun await(
        mangaId: Long,
        dedupe: Boolean = true,
        /** Filter excluded scanlators & bookmarked/unbookmarked filter */
        applyFilter: Boolean = false,
    ): List<Chapter> {
        return transformMergedChapters(
            getMergedReferencesById.await(mangaId),
            getFromDatabase(mangaId, applyFilter),
            dedupe,
        )
    }

    suspend fun subscribe(
        mangaId: Long,
        dedupe: Boolean = true,
        /** Filter excluded scanlators & bookmarked/unbookmarked filter */
        applyFilter: Boolean = false,
    ): Flow<List<Chapter>> {
        return try {
            chapterRepository.getMergedChapterByMangaIdAsFlow(mangaId, applyFilter)
                .combine(getMergedReferencesById.subscribe(mangaId)) { chapters, references ->
                    transformMergedChapters(references, chapters, dedupe)
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            flowOf(emptyList())
        }
    }

    private suspend fun getFromDatabase(
        mangaId: Long,
        /** Filter excluded scanlators & bookmarked/unbookmarked filter */
        applyFilter: Boolean = false,
    ): List<Chapter> {
        return try {
            chapterRepository.getMergedChapterByMangaId(mangaId, applyFilter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    private fun transformMergedChapters(
        mangaReferences: List<MergedMangaReference>,
        chapterList: List<Chapter>,
        dedupe: Boolean,
    ): List<Chapter> {
        return if (dedupe) dedupeChapterList(mangaReferences, chapterList) else chapterList
    }

    private fun dedupeChapterList(
        mangaReferences: List<MergedMangaReference>,
        chapterList: List<Chapter>,
    ): List<Chapter> {
        return when (mangaReferences.firstOrNull { it.mangaSourceId == MERGED_SOURCE_ID }?.chapterSortMode) {
            MergedMangaReference.CHAPTER_SORT_NONE -> chapterList
            MergedMangaReference.CHAPTER_SORT_PRIORITY -> dedupeByPriority(mangaReferences, chapterList)
            MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS -> {
                findSourceWithMostChapters(chapterList)?.let { mangaId ->
                    chapterList.filter { it.mangaId == mangaId }
                } ?: chapterList
            }
            MergedMangaReference.CHAPTER_SORT_HIGHEST_CHAPTER_NUMBER -> {
                findSourceWithHighestChapterNumber(chapterList)?.let { mangaId ->
                    chapterList.filter { it.mangaId == mangaId }
                } ?: chapterList
            }
            else -> chapterList
        }
    }

    private fun findSourceWithMostChapters(chapterList: List<Chapter>): Long? {
        // KMK -->
        return chapterList.groupingBy { it.mangaId }.eachCount().maxByOrNull { it.value }?.key
        // KMK <--
    }

    private fun findSourceWithHighestChapterNumber(chapterList: List<Chapter>): Long? {
        return chapterList.maxByOrNull { it.chapterNumber }?.mangaId
    }

    private fun dedupeByPriority(
        mangaReferences: List<MergedMangaReference>,
        chapterList: List<Chapter>,
    ): List<Chapter> {
        // KMK -->
        val priorities = mangaReferences.asReversed().associate { it.mangaId to it.chapterPriority }
        val donors = chapterList.groupBy { it.mangaId }.entries.sortedBy { priorities[it.key] ?: Int.MAX_VALUE }
        val head = ChapterNode(null)
        for ((_, chapters) in donors) {
            val earlier = mutableMapOf<Double, ChapterNode>()
            var node = head.next
            while (node != null) {
                val chapter = checkNotNull(node.chapter)
                // Numeric equality treats -0.0 and +0.0 alike; boxed map keys do not.
                if (chapter.isRecognizedNumber) earlier.putIfAbsent(chapter.chapterNumber + 0.0, node)
                node = node.next
            }
            var cursor = head
            for (chapter in chapters) {
                val match = if (chapter.isRecognizedNumber) earlier[chapter.chapterNumber + 0.0] else null
                if (match != null) {
                    cursor = match
                } else {
                    val added = ChapterNode(chapter, cursor.next)
                    cursor.next = added
                    cursor = added
                }
            }
        }
        return buildList {
            var next = head.next
            while (next != null) {
                val chapter = checkNotNull(next.chapter)
                val order = size.toLong()
                add(if (chapter.sourceOrder == order) chapter else chapter.copy(sourceOrder = order))
                next = next.next
            }
        }
    }

    private class ChapterNode(val chapter: Chapter?, var next: ChapterNode? = null)
    // KMK <--
}
