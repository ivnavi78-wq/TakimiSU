package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import exh.log.xLogE
import exh.metadata.metadata.RaisedSearchMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SourceSearchPagingSource(
    source: Source,
    private val query: String,
    private val filters: FilterList,
) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return source.getSearchManga(currentPage, query.sanitize(), filters)
    }
}

class SourcePopularPagingSource(source: Source) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return source.getPopularManga(currentPage)
    }
}

class SourceLatestPagingSource(source: Source) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return source.getLatestUpdates(currentPage)
    }
}

abstract class BaseSourcePagingSource(
    protected val source: Source,
    protected val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
) : SourcePagingSource() {

    // KMK -->
    private val seenManga = hashSetOf<String>()
    private val pageLock = Mutex()
    // KMK <--

    abstract suspend fun requestNextPage(currentPage: Int): MangasPage

    override suspend fun load(
        params: LoadParams<Long>,
    ): LoadResult<Long, /*SY --> */ Pair<Manga, RaisedSearchMetadata?>/*SY <-- */> {
        val page = params.key ?: 1

        return try {
            val mangasPage = withIOContext {
                requestNextPage(page.toInt())
            }

            // KMK -->
            if (mangasPage.mangas.isEmpty()) {
                if (params is LoadParams.Append && !mangasPage.hasNextPage &&
                    (mangasPage as? MetadataMangasPage)?.nextKey == null
                ) {
                    return LoadResult.Page(emptyList(), prevKey = null, nextKey = null)
                }
                throw NoResultsException()
            }
            // KMK <--
            // SY -->
            getPageLoadResult(params, mangasPage)
            // SY <--
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            xLogE("${this::class.simpleName}: Failed to load paging source", e)
            LoadResult.Error(e)
        }
    }

    // SY -->
    open suspend fun getPageLoadResult(
        params: LoadParams<Long>,
        mangasPage: MangasPage,
    ): LoadResult.Page<Long, /*SY --> */ Pair<Manga, RaisedSearchMetadata?>/*SY <-- */> {
        val page = params.key ?: 1

        // KMK -->
        val manga = persistPage(mangasPage)
        // KMK <--

        return LoadResult.Page(
            data = manga,
            prevKey = null,
            nextKey = if (mangasPage.hasNextPage) page + 1 else null,
        )
    }
    // SY <--

    // KMK -->
    protected suspend fun persistPage(page: MangasPage): List<Pair<Manga, RaisedSearchMetadata?>> = pageLock.withLock {
        val metadata = (page as? MetadataMangasPage)?.mangasMetadata
        val pageUrls = hashSetOf<String>()
        val rows = page.mangas.mapIndexedNotNull { index, item ->
            if (item.url in seenManga || !pageUrls.add(item.url)) return@mapIndexedNotNull null
            item.toDomainManga(source.id) to metadata?.getOrNull(index)
        }
        if (rows.isEmpty()) return@withLock emptyList()
        val saved = networkToLocalManga(rows.map { it.first })
        check(saved.size == rows.size) { "Incomplete catalogue page write" }
        val result = saved.mapIndexed { index, manga -> manga to rows[index].second }
        seenManga.addAll(pageUrls)
        result
    }

    // These sources only support forward paging. A next cursor cannot reload its preceding page.
    override fun getRefreshKey(state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>): Long? = null
    // KMK <--
}

class NoResultsException : Exception()
