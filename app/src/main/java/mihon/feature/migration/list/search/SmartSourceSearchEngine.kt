package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(
    extraSearchParams: String?,
    private val strictSelection: Boolean = false,
) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    override fun getTitle(result: SManga) = result.originalTitle

    override fun candidateKey(result: SManga): Any = result.url

    override fun rejectAmbiguousResults(): Boolean = strictSelection

    // KMK -->
    internal suspend fun findReplacement(
        source: Source,
        original: Manga,
        referenceTitles: List<String>,
        deep: Boolean,
    ): Manga? {
        val search = makeSearchAction(source)
        // An obsolete card often has the same title and would tie with its replacement.
        val replacements: SearchAction<SManga> = { query -> search(query).migrationCandidates(source.id, original) }
        val match = if (deep) {
            deepSearch(replacements, original.title, referenceTitles)
        } else {
            regularSearch(replacements, original.title, referenceTitles)
        }
        return match?.toDomainManga(source.id)
    }
    // KMK <--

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
        // KMK --> Some catalogues return 404 for a keyword with no matches.
        try {
            migrationRequest(source.id) {
                source.getSearchManga(1, query, source.getFilterList()).mangas
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val signal = SourceFailureSignal.from(e)
            if (signal.httpCode != 404 || signal.authentication || signal.challenge || signal.rateLimited ||
                signal.deferred || SourceFailureSignal.isTimeout(e)
            ) {
                throw e
            }
            emptyList()
        }
        // KMK <--
    }
}

// KMK -->
internal fun List<SManga>.migrationCandidates(sourceId: Long, original: Manga): List<SManga> =
    filter { it.url.isNotBlank() && (sourceId != original.source || it.url != original.url) }
// KMK <--

internal suspend fun <T> migrationRequest(sourceId: Long, block: suspend () -> T): T =
    SourceRateLimiter.withPermitOrDefer(sourceId, SourceRequestPriority.USER_ACTION) {
        try {
            // KMK -->
            LibraryCallCancellation.duringFetch(block = block)
            // KMK <--
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // KMK --> A chapter number in an extension message is not an HTTP response.
            SourceRateLimiter.onRequestFailure(sourceId, SourceFailureSignal.from(e), SourceRequestPriority.USER_ACTION)
            // KMK <--
            throw e
        }
    }
