package tachiyomi.data.source

import androidx.paging.PagingSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RaisedSearchMetadata
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import java.io.IOException

class CataloguePagePersistenceTest {

    @Test
    fun `retry preserves titles and their first metadata after a failed write`() = runTest {
        val persist = mockk<NetworkToLocalManga>()
        val source = mockk<Source> { every { id } returns 42L }
        val pager = object : BaseSourcePagingSource(source, persist) {
            override suspend fun requestNextPage(currentPage: Int): MangasPage = error("Unexpected network request")
        }
        val metadata = List(3) { mockk<RaisedSearchMetadata>() }
        val titles = listOf("a", "a", "b").map { urlValue ->
            SManga.create().apply {
                url = urlValue
                title = urlValue
            }
        }
        val page = MetadataMangasPage(titles, false, metadata)
        val params = PagingSource.LoadParams.Refresh<Long>(null, 20, false)
        var attempts = 0
        coEvery { persist(any<List<Manga>>(), true) } answers {
            if (++attempts == 1) throw IOException("fixture")
            firstArg<List<Manga>>()
        }

        val failure = runCatching { pager.getPageLoadResult(params, page) }.exceptionOrNull()
        (failure is IOException) shouldBe true
        val saved = pager.getPageLoadResult(params, page).data
        saved.map { it.first.url } shouldBe listOf("a", "b")
        saved.map { it.second } shouldBe listOf(metadata[0], metadata[2])
        pager.getPageLoadResult(params, page).data.size shouldBe 0
        attempts shouldBe 2
    }
}
