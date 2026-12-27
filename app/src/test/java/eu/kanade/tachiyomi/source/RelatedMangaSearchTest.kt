package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

// KMK -->
class RelatedMangaSearchTest {
    @Test
    fun `long titles keep every keyword and stream results while the first title is slow`() = runTest {
        val manga = object : SManga by SManga("/1", "Охотник за светом") {
            override val originalTitle = "Hunter of Light"
        }
        val queries = mutableListOf<String>()
        val seen = mutableListOf<String>()
        val filtersInUse = mutableListOf<FilterList>()
        var peak = 0
        var sharedFilters = false
        val source = TestSource { query, filters ->
            queries += query
            if (filtersInUse.any { it === filters }) sharedFilters = true
            filtersInUse.add(filters)
            peak = maxOf(peak, filtersInUse.size)
            delay(if (query == manga.title) 100 else 1)
            filtersInUse.removeAll { it === filters }
            MangasPage(listOf(manga), false)
        }
        source.getRelatedMangaListBySearch(manga) { (keyword, results), completed ->
            check(!completed && results.single() === manga)
            seen += keyword
        }
        check(peak == 2 && !sharedFilters)
        check(queries == listOf(manga.title, manga.originalTitle, "охотник", "за", "светом", "hunter", "of", "light"))
        check(seen.size == queries.size && seen.toSet() == queries.toSet() && seen.last() == manga.title)
    }

    @Test
    fun `ignore empty and duplicate searches without dropping the display label`() = runTest {
        val manga = object : SManga by SManga("/1", " -Moon- ") {
            override val originalTitle = "MOON"
        }
        val queries = mutableListOf<String>()
        val seen = mutableListOf<String>()
        val source = TestSource { query, _ ->
            queries += query
            MangasPage(listOf(manga), false)
        }
        source.getRelatedMangaListBySearch(manga) { result, _ -> seen += result.first }
        source.getRelatedMangaListBySearch(SManga("/2", " - ")) { _, _ -> error("Empty search") }
        check(queries == listOf("Moon") && seen == listOf(manga.title))
    }

    @Test
    fun `cancellation never starts queued searches`() = runTest {
        val queries = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val source = TestSource { query, _ ->
            queries += query
            if (queries.size == 2) started.complete(Unit)
            awaitCancellation()
        }
        val scan = async {
            source.getRelatedMangaListBySearch(SManga("/1", "One Two Three Four")) { _, _ -> error("Unexpected result") }
        }
        started.await()
        scan.cancelAndJoin()
        check(queries == listOf("One Two Three Four", "one"))
    }

    @Test
    fun pausedQueueStopsBothWorkersAndDoesNotBypassCardPolicy() = runTest {
        val calls = mutableListOf<String>()
        val source = TestSource { _, _ -> error("Unrestricted search") }
        val policy = RelatedSearchPlan(
            search = { current, query ->
                check(current === source)
                calls += query
                null
            },
            extension = { _, _ -> error("Unexpected custom source") },
        )
        withContext(policy) {
            source.getRelatedMangaListBySearch(SManga("/one", "One Two Three Four")) { _, _ -> error("Unexpected result") }
        }
        check(calls == listOf("One Two Three Four"))
    }

    private class TestSource(val search: suspend (String, FilterList) -> MangasPage) : Source {
        override val id = 1L
        override val name = "test"
        override val supportsLatest = false
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = search(query, filters)
        override suspend fun getPopularManga(page: Int) = error("Unexpected")
        override suspend fun getLatestUpdates(page: Int) = error("Unexpected")
        override suspend fun getPageList(chapter: SChapter) = error("Unexpected")
        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ) = error("Unexpected")
    }
}
// KMK <--
