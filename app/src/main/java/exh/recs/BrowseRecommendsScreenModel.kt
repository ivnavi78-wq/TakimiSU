package exh.recs

import androidx.paging.PagingState
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreenModel
import exh.metadata.metadata.RaisedSearchMetadata
import exh.recs.sources.RECOMMENDS_SOURCE
import exh.recs.sources.RecommendationPagingSource
import exh.recs.sources.RecommendationSource
import exh.recs.sources.StaticResultPagingSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import tachiyomi.data.source.NoResultsException
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BrowseRecommendsScreenModel(
    private val args: BrowseRecommendsScreen.Args,
    private val getManga: GetManga = Injekt.get(),
) : BrowseSourceScreenModel(
    sourceId = when (args) {
        is BrowseRecommendsScreen.Args.SingleSourceManga -> args.sourceId
        is BrowseRecommendsScreen.Args.MergedSourceMangas -> args.results.recAssociatedSourceId ?: RECOMMENDS_SOURCE
    },
    listingQuery = null,
) {
    // KMK -->
    data class Header(val name: String, val category: StringResource)

    private val header = MutableStateFlow<Header?>(null)
    val recommendationHeader = header.asStateFlow()

    override fun createSourcePagingSource(query: String, filters: FilterList): SourcePagingSource =
        object : SourcePagingSource() {
            private var delegate: RecommendationPagingSource? = null

            override fun getRefreshKey(state: PagingState<Long, Pair<Manga, RaisedSearchMetadata?>>): Long? = null

            override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Pair<Manga, RaisedSearchMetadata?>> {
                val source = try {
                    delegate ?: createRecommendationSource().also {
                        delegate = it
                        header.value = Header(it.name, it.category)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return LoadResult.Error(e)
                }
                return source.load(params)
            }
        }

    private suspend fun createRecommendationSource(): RecommendationPagingSource = when (args) {
        is BrowseRecommendsScreen.Args.MergedSourceMangas -> StaticResultPagingSource(args.results)
        is BrowseRecommendsScreen.Args.SingleSourceManga -> {
            val manga = getManga.await(args.mangaId) ?: throw NoResultsException()
            RecommendationPagingSource.createSources(manga, RecommendationSource(sourceId))
                .firstOrNull { it::class.qualifiedName == args.recommendationSourceName }
                ?: throw NoResultsException()
        }
    }
    // KMK <--

    override fun Flow<Manga>.combineMetadata(metadata: RaisedSearchMetadata?): Flow<Pair<Manga, RaisedSearchMetadata?>> {
        // Overridden to prevent our custom metadata from being replaced from a cache
        return flatMapLatest { manga -> flowOf(manga to metadata) }
    }

    init {
        mutableState.update { it.copy(filterable = false) }
    }
}
