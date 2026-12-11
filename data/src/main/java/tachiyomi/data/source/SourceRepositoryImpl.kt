package tachiyomi.data.source

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.source.model.SourceWithCount
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.SourcePagingSource
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.source.model.Source as DomainSource

class SourceRepositoryImpl(
    private val sourceManager: SourceManager,
    private val handler: DatabaseHandler,
) : SourceRepository {

    override fun getSources(): Flow<List<DomainSource>> {
        return sourceManager.sources.map { sources ->
            sources.map(::mapSourceToDomainSource)
        }
    }

    override fun getOnlineSources(): Flow<List<DomainSource>> {
        return sourceManager.sources.map { sources ->
            sources
                .filterIsInstance<HttpSource>()
                .map(::mapSourceToDomainSource)
        }
    }

    override fun getSourcesWithFavoriteCount(): Flow<List<Pair<DomainSource, Long>>> {
        return combine(
            handler.subscribeToList { mangasQueries.getSourceIdWithFavoriteCount() },
            sourceManager.sources,
        ) { sourceCounts, sources ->
            // KMK -->
            val installed = sources.associateBy { it.id }
            sourceCounts
                // SY -->
                .filterNot { it.source == MERGED_SOURCE_ID }
                // SY <--
                .map { (sourceId, count) ->
                    val source = installed[sourceId] ?: sourceManager.resolveSource(sourceId)
                    mapSourceToDomainSource(source) to count
                }
            // KMK <--
        }
    }

    override fun getSourcesWithNonLibraryManga(): Flow<List<SourceWithCount>> {
        val sourceIdWithNonLibraryManga =
            handler.subscribeToList { mangasQueries.getSourceIdsWithNonLibraryManga() }
        return combine(sourceIdWithNonLibraryManga, sourceManager.sources) { sourceCounts, sources ->
            // KMK -->
            val installed = sources.associateBy { it.id }
            sourceCounts.map { (sourceId, count) ->
                val source = installed[sourceId] ?: sourceManager.resolveSource(sourceId)
                // KMK <--
                val domainSource = mapSourceToDomainSource(source)
                SourceWithCount(domainSource, count)
            }
        }
    }

    override fun search(
        sourceId: Long,
        query: String,
        filterList: FilterList,
    ): SourcePagingSource {
        val source = sourceManager.getOrStub(sourceId)
        // SY -->
        if (source.isEhBasedSource()) {
            return EHentaiSearchPagingSource(source, query, filterList)
        }
        // SY <--
        return SourceSearchPagingSource(source, query, filterList)
    }

    override fun getPopular(sourceId: Long): SourcePagingSource {
        val source = sourceManager.getOrStub(sourceId)
        // SY -->
        if (source.isEhBasedSource()) {
            return EHentaiPopularPagingSource(source)
        }
        // SY <--
        return SourcePopularPagingSource(source)
    }

    override fun getLatest(sourceId: Long): SourcePagingSource {
        val source = sourceManager.getOrStub(sourceId)
        // SY -->
        if (source.isEhBasedSource()) {
            return EHentaiLatestPagingSource(source)
        }
        // SY <--
        return SourceLatestPagingSource(source)
    }

    private fun mapSourceToDomainSource(source: Source): DomainSource = DomainSource(
        id = source.id,
        lang = source.lang,
        name = source.name,
        supportsLatest = source.supportsLatest,
        isStub = source is StubSource,
    )
}
