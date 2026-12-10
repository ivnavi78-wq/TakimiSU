package tachiyomi.domain.chapter.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.manga.model.Manga

interface ChapterRepository {

    suspend fun addAll(chapters: List<Chapter>): List<Chapter>

    /** Apply a refresh only against the observed chapter snapshot, in one DB transaction. */
    suspend fun applySourceRefresh(
        manga: Manga,
        expected: List<Chapter>,
        removedIds: List<Long>,
        added: List<Chapter>,
        updated: List<ChapterUpdate>,
        preserveMissingState: Boolean = true,
    ): List<Chapter> = error("Atomic chapter refresh is not supported")

    suspend fun update(chapterUpdate: ChapterUpdate)

    suspend fun updateAll(chapterUpdates: List<ChapterUpdate>)

    suspend fun removeChaptersWithIds(chapterIds: List<Long>)

    suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean = false): List<Chapter>

    // KMK -->
    suspend fun getReleaseDatesByMangaIds(mangaIds: List<Long>): Map<Long, List<Long>>
    // KMK <--

    suspend fun getScanlatorsByMangaId(mangaId: Long): List<String>

    fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>>

    suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter>

    suspend fun getChapterById(id: Long): Chapter?

    suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean = false): Flow<List<Chapter>>

    suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter?

    // SY -->
    suspend fun getChapterByUrl(url: String): List<Chapter>

    suspend fun getMergedChapterByMangaId(mangaId: Long, applyFilter: Boolean = false): List<Chapter>

    suspend fun getMergedChapterByMangaIdAsFlow(
        mangaId: Long,
        applyFilter: Boolean = false,
    ): Flow<List<Chapter>>

    suspend fun getScanlatorsByMergeId(mangaId: Long): List<String>

    fun getScanlatorsByMergeIdAsFlow(mangaId: Long): Flow<List<String>>
    // SY <--
}
