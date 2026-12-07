package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(
    extraSearchParams: String?,
    private val strictSelection: Boolean = false,
) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    override fun getTitle(result: SManga) = result.originalTitle

    override fun candidateKey(result: SManga): Any = result.url

    override fun rejectAmbiguousResults(): Boolean = strictSelection

    suspend fun regularSearch(
        source: Source,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): Manga? {
        return regularSearch(makeSearchAction(source), title, referenceTitles).let {
            it?.toDomainManga(source.id)
        }
    }

    suspend fun deepSearch(
        source: Source,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): Manga? {
        return deepSearch(makeSearchAction(source), title, referenceTitles).let {
            it?.toDomainManga(source.id)
        }
    }

    private fun makeSearchAction(source: Source): SearchAction<SManga> = { query ->
        source.getSearchManga(1, query, source.getFilterList()).mangas
    }
}
