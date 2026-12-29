package tachiyomi.data.manga

import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MangaRepository
import java.time.LocalDate
import java.time.ZoneId

class MangaRepositoryImpl(
    private val handler: DatabaseHandler,
    // KMK -->
    private val customMangaRepository: CustomMangaRepository,
    // KMK <--
) : MangaRepository {

    override suspend fun getMangaById(id: Long): Manga {
        return handler.awaitOne { mangasQueries.getMangaById(id, MangaMapper::mapManga) }
    }

    override suspend fun getMangaByIdOrNull(id: Long): Manga? =
        handler.awaitOneOrNull { mangasQueries.getMangaById(id, MangaMapper::mapManga) }

    override suspend fun getMangaByIdAsFlow(id: Long): Flow<Manga> {
        return handler.subscribeToOne { mangasQueries.getMangaById(id, MangaMapper::mapManga) }
    }

    override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        return handler.awaitOneOrNull {
            mangasQueries.getMangaByUrlAndSource(
                url,
                sourceId,
                MangaMapper::mapManga,
            )
        }
    }

    override suspend fun getAllByUrlAndSourceId(url: String, sourceId: Long): List<Manga> {
        return handler.awaitList { mangasQueries.getAllByUrlAndSource(url, sourceId, MangaMapper::mapManga) }
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        return handler.subscribeToOneOrNull {
            mangasQueries.getMangaByUrlAndSource(
                url,
                sourceId,
                MangaMapper::mapManga,
            )
        }
    }

    override suspend fun getFavorites(): List<Manga> {
        return handler.awaitList { mangasQueries.getFavorites(MangaMapper::mapManga) }
    }

    override suspend fun getReadMangaNotInLibrary(): List<Manga> {
        return handler.awaitList { mangasQueries.getReadMangaNotInLibrary(MangaMapper::mapManga) }
    }

    override suspend fun getLibraryManga(): List<LibraryManga> {
        return handler.awaitList { libraryViewQueries.library(MangaMapper::mapLibraryManga) }
    }

    override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> {
        return handler.subscribeToList { libraryViewQueries.library(MangaMapper::mapLibraryManga) }
    }

    override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> {
        return handler.subscribeToList { mangasQueries.getFavoriteBySourceId(sourceId, MangaMapper::mapManga) }
    }

    override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> {
        return handler.awaitList {
            mangasQueries.getDuplicateLibraryManga(id, title, MangaMapper::mapMangaWithChapterCount)
        }
    }

    override suspend fun getUpcomingManga(statuses: Set<Long>): Flow<List<Manga>> {
        val epochMillis = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond() * 1000
        return handler.subscribeToList {
            mangasQueries.getUpcomingManga(epochMillis, statuses, MangaMapper::mapManga)
        }
    }

    override suspend fun resetViewerFlags(): Boolean {
        return try {
            handler.await { mangasQueries.resetViewerFlags() }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    // KMK -->
    override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
        handler.await(inTransaction = true) {
            val target = categoryIds.toSet()
            val current = categoriesQueries.getCategoriesByMangaId(mangaId).executeAsList()
            val currentIds = current.map { it.id }.toSet()
            if (current.size == target.size && currentIds == target) return@await
            replaceCategories(mangaId, currentIds, target)
        }
    }

    override suspend fun setMangaCategoriesIfUnchanged(
        mangaId: Long,
        sourceId: Long,
        url: String,
        expectedCategoryIds: Set<Long>,
        categoryIds: List<Long>,
    ): Boolean = handler.await(inTransaction = true) {
        val manga = mangasQueries.getMangaById(mangaId, MangaMapper::mapManga).executeAsOneOrNull()
            ?: return@await false
        if (!manga.favorite || manga.source != sourceId || manga.url != url) return@await false
        val current = categoriesQueries.getCategoriesByMangaId(mangaId).executeAsList()
            .map { it.id }.filter { it > 0L }.toSet()
        if (current != expectedCategoryIds.filter { it > 0L }.toSet()) return@await false
        val target = categoryIds.toSet()
        if (target.any { it <= 0L }) return@await false
        val valid = categoriesQueries.getCategories().executeAsList().map { it.id }.toSet()
        if (!valid.containsAll(target)) return@await false
        if (current != target) replaceCategories(mangaId, current, target)
        true
    }

    private fun Database.replaceCategories(mangaId: Long, current: Set<Long>, target: Set<Long>) {
        // Replacing the join rows must not advance revisions for retained categories.
        mangas_categoriesQueries.deleteMangaCategoryByMangaId(mangaId)
        current.forEach { id ->
            if (id > 0L && id !in target) sync_linksQueries.advanceCategoryLink(mangaId, id, true)
        }
        target.forEach { id ->
            mangas_categoriesQueries.insert(mangaId, id)
            if (id > 0L && id !in current) sync_linksQueries.advanceCategoryLink(mangaId, id, false)
        }
    }
    // KMK <--

    override suspend fun updateFetchScheduleIfUnchanged(expected: Manga, interval: Int, nextUpdate: Long): Boolean =
        handler.await(inTransaction = true) {
            val live = mangasQueries.getMangaById(expected.id, MangaMapper::mapManga).executeAsOneOrNull()
                ?: return@await false
            if (live.source != expected.source || live.url != expected.url ||
                live.fetchInterval != expected.fetchInterval || live.nextUpdate != expected.nextUpdate ||
                live.lastUpdate != expected.lastUpdate || live.chapterFlags != expected.chapterFlags ||
                live.favorite != expected.favorite || live.favoriteModifiedAt != expected.favoriteModifiedAt
            ) {
                return@await false
            }
            if (live.fetchInterval == interval && live.nextUpdate == nextUpdate) return@await true
            mangasQueries.updateFetchSchedule(interval.toLong(), nextUpdate, expected.id)
            true
        }

    override suspend fun update(update: MangaUpdate): Boolean {
        return try {
            partialUpdate(listOf(update))
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return try {
            partialUpdate(mangaUpdates)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun insertNetworkManga(
        manga: List<Manga>,
        // KMK -->
        updateInfo: Boolean,
        // KMK <--
    ): List<Manga> {
        return handler.await(inTransaction = true) {
            // KMK --> Query the highest row once per network batch. Existing titles keep their IDs.
            var highestId = mangasQueries.highestMangaId().executeAsOneOrNull() ?: 0L
            val sequence by lazy(LazyThreadSafetyMode.NONE) { handler.legacyMangaSequence() }
            manga.map {
                val newId = customMangaRepository.nextMangaId(highestId) { sequence }
                if (newId == null) {
                    // Preserve access to existing titles but never reassign an unknown file owner.
                    return@map checkNotNull(
                        mangasQueries.getAllByUrlAndSource(it.url, it.source, MangaMapper::mapManga).executeAsList().singleOrNull(),
                    ) { "Cannot allocate a manga ID while custom metadata is unreadable" }
                }
                mangasQueries.insertNetworkManga(
                    newId = newId,
                    // KMK <--
                    source = it.source,
                    url = it.url,
                    // SY -->
                    title = it.ogTitle,
                    artist = it.ogArtist,
                    author = it.ogAuthor,
                    thumbnailUrl = it.ogThumbnailUrl,
                    description = it.ogDescription,
                    genre = it.ogGenre,
                    status = it.ogStatus,
                    // SY <--
                    favorite = it.favorite,
                    lastUpdate = it.lastUpdate,
                    nextUpdate = it.nextUpdate,
                    calculateInterval = it.fetchInterval.toLong(),
                    initialized = it.initialized,
                    viewerFlags = it.viewerFlags,
                    chapterFlags = it.chapterFlags,
                    coverLastModified = it.coverLastModified,
                    dateAdded = it.dateAdded,
                    updateStrategy = it.updateStrategy,
                    version = it.version,
                    memo = it.memo,
                    // SY -->
                    updateTitle = it.ogTitle.isNotBlank(),
                    updateCover = !it.ogThumbnailUrl.isNullOrBlank(),
                    // SY <--
                    updateDetails = it.initialized,
                    // KMK -->
                    updateInfo = updateInfo,
                    // KMK <--
                    mapper = MangaMapper::mapManga,
                )
                    .executeAsOne()
                    // KMK -->
                    .also { saved -> highestId = maxOf(highestId, saved.id) }
                // KMK <--
            }
        }
    }

    private suspend fun partialUpdate(mangaUpdates: List<MangaUpdate>) {
        if (mangaUpdates.isEmpty()) return
        handler.await(inTransaction = true) {
            mangaUpdates.forEach { value ->
                mangasQueries.update(
                    source = value.source,
                    url = value.url,
                    artist = value.artist,
                    author = value.author,
                    description = value.description,
                    genre = value.genre?.let(StringListColumnAdapter::encode),
                    title = value.title,
                    status = value.status,
                    thumbnailUrl = value.thumbnailUrl,
                    favorite = value.favorite,
                    lastUpdate = value.lastUpdate,
                    nextUpdate = value.nextUpdate,
                    calculateInterval = value.fetchInterval?.toLong(),
                    initialized = value.initialized,
                    viewer = value.viewerFlags,
                    chapterFlags = value.chapterFlags,
                    coverLastModified = value.coverLastModified,
                    dateAdded = value.dateAdded,
                    mangaId = value.id,
                    updateStrategy = value.updateStrategy?.let(UpdateStrategyColumnAdapter::encode),
                    version = value.version,
                    isSyncing = 0,
                    notes = value.notes,
                    memo = value.memo?.let(MemoColumnAdapter::encode),
                )
            }
        }
    }

    // SY -->
    override suspend fun getMangaBySourceId(sourceId: Long): List<Manga> {
        return handler.awaitList { mangasQueries.getBySource(sourceId, MangaMapper::mapManga) }
    }

    override suspend fun getAll(): List<Manga> {
        return handler.awaitList { mangasQueries.getAll(MangaMapper::mapManga) }
    }

    override suspend fun deleteManga(mangaId: Long) {
        handler.await { mangasQueries.deleteById(mangaId) }
    }

    override suspend fun getReadMangaNotInLibraryView(): List<LibraryManga> {
        return handler.awaitList { libraryViewQueries.readMangaNonLibrary(MangaMapper::mapLibraryManga) }
    }
    // SY <--
}
