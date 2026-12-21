package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

// KMK -->
class MigrationSearchTest {
    @Test
    fun obsoleteCardDoesNotCompeteWithAReplacementOnItsOwnSource() = runBlocking {
        val original = Manga.create().copy(source = 7L, url = "/old", ogTitle = "Amber Lake")
        val search = object : BaseSmartSearchEngine<SManga>() {
            override fun getTitle(result: SManga) = result.originalTitle
            override fun candidateKey(result: SManga) = result.url
            override fun rejectAmbiguousResults() = true
            suspend fun find(sourceId: Long, vararg urls: String): String? {
                val hits = urls.map { SManga(it, original.title) }
                return regularSearch({ hits.migrationCandidates(sourceId, original) }, original.title)?.url
            }
        }
        check(search.find(7L, "/old", " ", "/new") == "/new")
        check(search.find(7L, "/old", "/new", "/other") == null)
        check(search.find(7L, "/old") == null)
        check(search.find(8L, "/old") == "/old")
    }

    @Test
    fun verifyInPriorityOrderWithBoundedLookahead() = runBlocking {
        val seen = mutableListOf<Int>()
        val verified = mutableListOf<Int>()
        val secondReady = CompletableDeferred<Unit>()
        var cancelled = false
        val result = withTimeout(5_000) {
            firstVerifiedInOrder(
                (1..9).toList(),
                discover = { id ->
                    seen += id
                    when (id) {
                        1 -> secondReady.await()
                        2 -> secondReady.complete(Unit)
                        3 -> try {
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    }
                    id
                },
                verify = { id, hit ->
                    verified += id
                    hit.takeIf { it == 2 }
                },
            )
        }
        check(result == 2 && verified == listOf(1, 2) && cancelled)
        check(seen.size <= 4 && 5 !in seen)
    }

    @Test
    fun equivalentQueriesAreSentOnceAndDistinctCardsRemainAmbiguous() = runBlocking {
        val search = object : BaseSmartSearchEngine<String>() {
            override fun getTitle(result: String) = result.substringBefore('#')
            override fun rejectAmbiguousResults() = true
            suspend fun find(action: SearchAction<String>) =
                regularSearch(action, "Amber — Lake", listOf("amber – lake", "Amber - Lake"))
        }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        check(
            search.find {
                calls.incrementAndGet()
                listOf("Amber - Lake#1", "Amber - Lake#2")
            } == null,
        )
        check(calls.get() == 1)
    }
}
// KMK <--
