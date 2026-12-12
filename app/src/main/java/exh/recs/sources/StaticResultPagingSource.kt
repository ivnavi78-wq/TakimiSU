package exh.recs.sources

import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import exh.metadata.metadata.RankedSearchMetadata
import exh.recs.batch.RankedSearchResults
import tachiyomi.domain.manga.model.Manga

class StaticResultPagingSource(
    val data: RankedSearchResults,
) : RecommendationPagingSource(Manga.create()) {

    override val name: String get() = data.recSourceName
    override val category: StringResource get() = StringResource(data.recSourceCategoryResId)
    override val associatedSourceId: Long? get() = data.recAssociatedSourceId

    // KMK -->
    // One stable ordering per paging source. Only materialize metadata for the requested page.
    private val ranked = data.results.map { it.key to it.value }

    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        val start = (currentPage.toLong() - 1L) * PAGE_SIZE
        if (start < 0 || start >= ranked.size) return MetadataMangasPage(emptyList(), false, emptyList())
        val end = minOf(start + PAGE_SIZE, ranked.size.toLong()).toInt()
        val page = ranked.subList(start.toInt(), end)
        return MetadataMangasPage(
            mangas = page.map { it.first },
            hasNextPage = end < ranked.size,
            mangasMetadata = page.map { (_, count) -> RankedSearchMetadata().also { it.rank = count } },
        )
    }
    // KMK <--

    companion object {
        const val PAGE_SIZE = 25
    }
}
